package io.github.screenshoteditor

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Annotations are kept as vectors in image pixel coordinates so the eraser can remove them. */
sealed interface Mark {
    fun moved(dx: Float, dy: Float): Mark
}

data class StrokeMark(val points: List<Offset>, val color: Int, val width: Float, val highlighter: Boolean) : Mark {
    override fun moved(dx: Float, dy: Float) = copy(points = points.map { Offset(it.x + dx, it.y + dy) })
}

data class RectMark(val a: Offset, val b: Offset, val color: Int, val width: Float) : Mark {
    override fun moved(dx: Float, dy: Float) = copy(a = a + Offset(dx, dy), b = b + Offset(dx, dy))
}

data class ArrowMark(val from: Offset, val to: Offset, val color: Int, val width: Float) : Mark {
    override fun moved(dx: Float, dy: Float) = copy(from = from + Offset(dx, dy), to = to + Offset(dx, dy))
}

data class TextMark(val pos: Offset, val text: String, val color: Int, val size: Float) : Mark {
    override fun moved(dx: Float, dy: Float) = copy(pos = pos + Offset(dx, dy))
}

/**
 * One editing state. [bitmap] is never modified in place: crop and redaction make a new bitmap,
 * so undo can keep earlier states by reference.
 */
class Doc(val bitmap: Bitmap, val marks: List<Mark>)

object Render {
    fun draw(c: Canvas, m: Mark) {
        when (m) {
            is StrokeMark -> drawStroke(c, m)
            is RectMark -> c.drawRect(
                min(m.a.x, m.b.x), min(m.a.y, m.b.y), max(m.a.x, m.b.x), max(m.a.y, m.b.y),
                strokePaint(m.color, m.width).apply { strokeJoin = Paint.Join.MITER },
            )
            is ArrowMark -> drawArrow(c, m)
            is TextMark -> drawText(c, m)
        }
    }

    private fun strokePaint(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun highlighterWidth(width: Float) = width * 3f

    private fun drawStroke(c: Canvas, m: StrokeMark) {
        val p = if (m.highlighter) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = (m.color and 0x00FFFFFF) or (0xB0 shl 24)
                style = Paint.Style.STROKE
                strokeWidth = highlighterWidth(m.width)
                strokeCap = Paint.Cap.SQUARE
                strokeJoin = Paint.Join.ROUND
                // Multiply keeps dark text under the highlight readable, like a real highlighter.
                blendMode = BlendMode.MULTIPLY
            }
        } else strokePaint(m.color, m.width)
        val pts = m.points
        if (pts.size == 1) {
            c.drawPoint(pts[0].x, pts[0].y, p)
            return
        }
        val path = Path()
        path.moveTo(pts[0].x, pts[0].y)
        for (i in 1 until pts.size) {
            val prev = pts[i - 1]
            val cur = pts[i]
            // Smooth through midpoints.
            path.quadTo(prev.x, prev.y, (prev.x + cur.x) / 2f, (prev.y + cur.y) / 2f)
        }
        path.lineTo(pts.last().x, pts.last().y)
        c.drawPath(path, p)
    }

    fun arrowHead(width: Float) = width * 4f + 10f

    private fun drawArrow(c: Canvas, m: ArrowMark) {
        val dx = m.to.x - m.from.x
        val dy = m.to.y - m.from.y
        val len = hypot(dx, dy)
        if (len < 0.5f) return
        val ux = dx / len
        val uy = dy / len
        val head = min(arrowHead(m.width), len)
        val p = strokePaint(m.color, m.width)
        // Stop the shaft inside the head so the round cap doesn't poke past the tip.
        val endX = m.to.x - ux * head * 0.6f
        val endY = m.to.y - uy * head * 0.6f
        c.drawLine(m.from.x, m.from.y, endX, endY, p)
        val bx = m.to.x - ux * head
        val by = m.to.y - uy * head
        val half = head * 0.55f
        val tri = Path().apply {
            moveTo(m.to.x, m.to.y)
            lineTo(bx - uy * half, by + ux * half)
            lineTo(bx + uy * half, by - ux * half)
            close()
        }
        c.drawPath(tri, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = m.color; style = Paint.Style.FILL })
    }

    fun textPaint(m: TextMark) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = m.color
        textSize = m.size
        typeface = Typeface.DEFAULT_BOLD
    }

    /** Text is anchored at its top-left corner. Returns left, top, right, bottom. */
    fun textBounds(m: TextMark): FloatArray {
        val p = textPaint(m)
        val lines = m.text.split('\n')
        val w = lines.maxOf { p.measureText(it) }
        val h = p.fontSpacing * lines.size
        return floatArrayOf(m.pos.x, m.pos.y, m.pos.x + w, m.pos.y + h)
    }

    private fun drawText(c: Canvas, m: TextMark) {
        val p = textPaint(m)
        val fm = p.fontMetrics
        m.text.split('\n').forEachIndexed { i, line ->
            c.drawText(line, m.pos.x, m.pos.y + i * p.fontSpacing - fm.ascent, p)
        }
    }

    /**
     * Burns the annotations into a brand-new ARGB_8888 bitmap. Drawing into a fresh bitmap
     * (instead of copying) also drops anything attached to the source bitmap, such as an HDR gain map.
     */
    fun flatten(doc: Doc): Bitmap {
        val src = doc.bitmap
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(src, 0f, 0f, null)
        doc.marks.forEach { draw(c, it) }
        return out
    }
}

enum class RedactStyle { Box, Pixelate }

object Redact {
    /** Rounds outward and clamps to the image, so no partially covered pixel survives at the edge. */
    fun pixelRect(l: Float, t: Float, r: Float, b: Float, w: Int, h: Int) = Rect(
        floor(min(l, r)).toInt().coerceIn(0, w),
        floor(min(t, b)).toInt().coerceIn(0, h),
        ceil(max(l, r)).toInt().coerceIn(0, w),
        ceil(max(t, b)).toInt().coerceIn(0, h),
    )

    /**
     * Flattens every annotation into the image, then overwrites the pixels inside [r].
     * The original pixel values are gone from the result, not hidden under a layer.
     */
    fun apply(doc: Doc, r: Rect, style: RedactStyle): Doc {
        val out = Render.flatten(doc)
        if (r.isEmpty) return Doc(out, emptyList())
        when (style) {
            RedactStyle.Box -> {
                val w = r.width()
                val px = IntArray(w * r.height()) { 0xFF000000.toInt() }
                out.setPixels(px, 0, w, r.left, r.top, w, r.height())
            }
            RedactStyle.Pixelate -> pixelate(out, r, max(12, max(out.width, out.height) / 60))
        }
        return Doc(out, emptyList())
    }

    /** Replaces each block with the average of its pixels. Blocks are large enough that text is unreadable. */
    private fun pixelate(bmp: Bitmap, r: Rect, block: Int) {
        val w = r.width()
        val h = r.height()
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, r.left, r.top, w, h)
        var by = 0
        while (by < h) {
            val bh = min(block, h - by)
            var bx = 0
            while (bx < w) {
                val bw = min(block, w - bx)
                var a = 0L; var rr = 0L; var g = 0L; var b = 0L
                for (y in by until by + bh) for (x in bx until bx + bw) {
                    val c = px[y * w + x]
                    a += (c ushr 24) and 0xFF; rr += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF
                }
                val n = (bw * bh).toLong()
                val avg = ((a / n).toInt() shl 24) or ((rr / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
                for (y in by until by + bh) java.util.Arrays.fill(px, y * w + bx, y * w + bx + bw, avg)
                bx += block
            }
            by += block
        }
        bmp.setPixels(px, 0, w, r.left, r.top, w, h)
    }
}

object Hit {
    private fun segDist(p: Offset, a: Offset, b: Offset): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val l2 = dx * dx + dy * dy
        if (l2 == 0f) return (p - a).getDistance()
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0f, 1f)
        return (p - Offset(a.x + t * dx, a.y + t * dy)).getDistance()
    }

    fun touches(m: Mark, p: Offset, radius: Float): Boolean = when (m) {
        is StrokeMark -> {
            val r = radius + (if (m.highlighter) Render.highlighterWidth(m.width) else m.width) / 2f
            if (m.points.size == 1) (p - m.points[0]).getDistance() <= r
            else m.points.zipWithNext().any { (a, b) -> segDist(p, a, b) <= r }
        }
        is ArrowMark -> segDist(p, m.from, m.to) <= radius + m.width / 2f + Render.arrowHead(m.width) / 3f
        is RectMark -> {
            val tl = Offset(min(m.a.x, m.b.x), min(m.a.y, m.b.y))
            val br = Offset(max(m.a.x, m.b.x), max(m.a.y, m.b.y))
            val tr = Offset(br.x, tl.y)
            val bl = Offset(tl.x, br.y)
            val r = radius + m.width / 2f
            segDist(p, tl, tr) <= r || segDist(p, tr, br) <= r || segDist(p, br, bl) <= r || segDist(p, bl, tl) <= r
        }
        is TextMark -> {
            val b = Render.textBounds(m)
            p.x >= b[0] - radius && p.x <= b[2] + radius && p.y >= b[1] - radius && p.y <= b[3] + radius
        }
    }
}
