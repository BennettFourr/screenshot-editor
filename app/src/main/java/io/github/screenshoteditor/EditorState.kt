package io.github.screenshoteditor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class Tool(val label: String) {
    Crop("Crop"), Pen("Pen"), Highlighter("Marker"), Eraser("Eraser"),
    Text("Text"), Box("Box"), Arrow("Arrow"), Redact("Redact"),
}

class CropRatio(val label: String, val value: Float?)

private enum class Grip { TL, TR, BL, BR, L, T, R, B, Move }

/** Everything about the open image and the editing session. Lives in a ViewModel so rotation keeps it. */
class EditorState {
    var doc by mutableStateOf<Doc?>(null)
        private set
    var format = OutFormat.Png
        private set
    var loading by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var dirty by mutableStateOf(false)

    private val undoStack = ArrayDeque<Doc>()
    private val redoStack = ArrayDeque<Doc>()
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    var tool by mutableStateOf(Tool.Pen)
        private set
    var penColor by mutableIntStateOf(0xFFE53935.toInt())
    var markerColor by mutableIntStateOf(0xFFFDD835.toInt())
    /** Stroke size on a 1..40 scale; converted to pixels relative to the image's short edge. */
    var size by mutableFloatStateOf(10f)
    var redactStyle by mutableStateOf(RedactStyle.Box)

    /** One "size" unit in image pixels, fixed at load time so crop doesn't change stroke widths. */
    private var unit = 1f

    // In-progress gesture previews, in image coordinates.
    var live by mutableStateOf<Mark?>(null)
        private set
    var redactPreview by mutableStateOf<Rect?>(null)
        private set
    var eraserAt by mutableStateOf<Offset?>(null)
        private set
    var crop by mutableStateOf<Rect?>(null)
        private set
    var cropRatio by mutableStateOf<Float?>(null)
        private set

    // Text dialog: where new text goes, or which existing text is being edited.
    var textAt by mutableStateOf<Offset?>(null)
        private set
    var editingText by mutableStateOf<TextMark?>(null)
        private set

    // View transform: screen = (image * fit + fitOffset) * zoom + pan
    var viewSize by mutableStateOf(Size.Zero)
    var zoom by mutableFloatStateOf(1f)
        private set
    var pan by mutableStateOf(Offset.Zero)
        private set

    val color get() = if (tool == Tool.Highlighter) markerColor else penColor
    fun setColor(c: Int) { if (tool == Tool.Highlighter) markerColor = c else penColor = c }
    private val strokePx get() = size * unit
    val textPx get() = (16f + size * 4f) * unit

    fun open(l: Loaded) {
        doc = Doc(l.bitmap, emptyList())
        format = l.format
        unit = max(1f, min(l.bitmap.width, l.bitmap.height) / 1080f)
        undoStack.clear(); redoStack.clear(); flags()
        dirty = false
        tool = Tool.Pen
        clearGesture()
        resetView()
    }

    // ---- history ----

    private fun commit(next: Doc) {
        val cur = doc ?: return
        undoStack.addLast(cur)
        while (undoStack.size > 30) undoStack.removeFirst()
        redoStack.clear()
        doc = next
        dirty = true
        flags()
        if (tool == Tool.Crop) resetCrop()
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        doc?.let { redoStack.addLast(it) }
        doc = prev; dirty = true; flags(); afterHistory()
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        doc?.let { undoStack.addLast(it) }
        doc = next; dirty = true; flags(); afterHistory()
    }

    private fun afterHistory() {
        clearGesture()
        if (tool == Tool.Crop) resetCrop()
    }

    private fun flags() {
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
    }

    fun selectTool(t: Tool) {
        clearGesture()
        tool = t
        if (t == Tool.Crop) { cropRatio = null; resetCrop() } else crop = null
    }

    private fun clearGesture() {
        live = null; redactPreview = null; eraserAt = null; gestureStartDoc = null; grip = null; dragText = null
    }

    // ---- view transform ----

    private fun fitScale(): Float {
        val d = doc ?: return 1f
        if (viewSize.width <= 0f) return 1f
        return min(viewSize.width / d.bitmap.width, viewSize.height / d.bitmap.height) * 0.96f
    }

    private fun fitOffset(): Offset {
        val d = doc ?: return Offset.Zero
        val s = fitScale()
        return Offset((viewSize.width - d.bitmap.width * s) / 2f, (viewSize.height - d.bitmap.height * s) / 2f)
    }

    /** Values for drawing: image is scaled by [scale] and then translated by [origin]. */
    val scale get() = fitScale() * zoom
    val origin get() = fitOffset() * zoom + pan

    fun toImage(s: Offset) = (s - origin) / scale
    fun toScreen(p: Offset) = p * scale + origin

    fun resetView() { zoom = 1f; pan = Offset.Zero }
    val isZoomed get() = zoom != 1f || pan != Offset.Zero

    fun transform(centroid: Offset, panBy: Offset, zoomBy: Float) {
        val nz = (zoom * zoomBy).coerceIn(0.5f, 16f)
        val k = nz / zoom
        pan = centroid - (centroid - pan) * k + panBy
        zoom = nz
    }

    // ---- gestures (positions in screen pixels) ----

    private var gestureStartDoc: Doc? = null
    private var start = Offset.Zero
    private var grip: Grip? = null
    private var gripStartCrop: Rect? = null
    private var dragText: TextMark? = null
    private var lastScreen = Offset.Zero

    /** Returns true if this one-finger gesture edits, false if it should pan the view instead. */
    fun down(s: Offset, touchRadius: Float): Boolean {
        val d = doc ?: return false
        val p = toImage(s)
        start = p
        lastScreen = s
        when (tool) {
            Tool.Pen, Tool.Highlighter -> live = StrokeMark(listOf(p), color, strokePx, tool == Tool.Highlighter)
            Tool.Box -> live = RectMark(p, p, penColor, strokePx)
            Tool.Arrow -> live = ArrowMark(p, p, penColor, strokePx)
            Tool.Redact -> redactPreview = Rect(p, p)
            Tool.Eraser -> {
                gestureStartDoc = d
                eraseAt(s, touchRadius)
            }
            Tool.Text -> {
                val r = touchRadius / scale
                dragText = d.marks.lastOrNull { it is TextMark && Hit.touches(it, p, r) } as TextMark?
                return dragText != null
            }
            Tool.Crop -> {
                grip = cropGrip(s, touchRadius)
                gripStartCrop = crop
                return grip != null
            }
        }
        return true
    }

    fun move(s: Offset, touchRadius: Float) {
        val d = doc ?: return
        val p = toImage(s)
        when (tool) {
            Tool.Pen, Tool.Highlighter -> (live as? StrokeMark)?.let {
                if ((s - lastScreen).getDistance() >= 1.5f) {
                    live = it.copy(points = it.points + p)
                    lastScreen = s
                }
            }
            Tool.Box -> (live as? RectMark)?.let { live = it.copy(b = p) }
            Tool.Arrow -> (live as? ArrowMark)?.let { live = it.copy(to = p) }
            Tool.Redact -> redactPreview = Rect(start, p)
            Tool.Eraser -> eraseAt(s, touchRadius)
            Tool.Text -> dragText?.let { t ->
                val moved = t.moved(p.x - start.x, p.y - start.y) as TextMark
                doc = Doc(d.bitmap, d.marks.map { if (it === t || it === liveDrag) moved else it })
                liveDrag = moved
            }
            Tool.Crop -> dragCrop(p)
        }
    }

    private var liveDrag: TextMark? = null

    /** [moved] is false for a tap. */
    fun up(moved: Boolean) {
        val d = doc ?: return
        val minLen = 8f / scale
        when (tool) {
            Tool.Pen, Tool.Highlighter -> live?.let { commit(Doc(d.bitmap, d.marks + it)) }
            Tool.Box -> (live as? RectMark)?.let {
                if (abs(it.a.x - it.b.x) > minLen && abs(it.a.y - it.b.y) > minLen) commit(Doc(d.bitmap, d.marks + it))
            }
            Tool.Arrow -> (live as? ArrowMark)?.let {
                if ((it.to - it.from).getDistance() > minLen * 2) commit(Doc(d.bitmap, d.marks + it))
            }
            Tool.Redact -> redactPreview?.let {
                val r = Redact.pixelRect(it.left, it.top, it.right, it.bottom, d.bitmap.width, d.bitmap.height)
                if (r.width() >= 2 && r.height() >= 2) commit(Redact.apply(d, r, redactStyle))
            }
            Tool.Eraser -> gestureStartDoc?.let { before ->
                if (doc !== before) { doc = before; commit(Doc(before.bitmap, d.marks)) }
            }
            Tool.Text -> {
                val t = dragText
                val m = liveDrag
                if (t != null && m != null && moved) {
                    // The drag already updated doc in place; record it as one undo step.
                    val before = Doc(d.bitmap, d.marks.map { if (it === m) t else it })
                    doc = before
                    commit(Doc(d.bitmap, d.marks))
                } else if (!moved) {
                    if (t != null) editingText = t else textAt = Offset(start.x, start.y - textPx / 2f)
                }
            }
            Tool.Crop -> Unit
        }
        clearGesture()
        liveDrag = null
    }

    /** Called when a second finger turns a drawing gesture into pinch-zoom. */
    fun cancel() {
        val before = gestureStartDoc
        if (tool == Tool.Eraser && before != null) doc = before
        if (tool == Tool.Text && liveDrag != null) {
            val d = doc
            val t = dragText
            val m = liveDrag
            if (d != null && t != null) doc = Doc(d.bitmap, d.marks.map { if (it === m) t else it })
        }
        if (tool == Tool.Crop) gripStartCrop?.let { crop = it }
        clearGesture()
        liveDrag = null
    }

    /** A tap in the Text tool when nothing was dragged: open the dialog for new text. */
    fun tapText(s: Offset) {
        val p = toImage(s)
        val d = doc ?: return
        val hit = d.marks.lastOrNull { it is TextMark && Hit.touches(it, p, 0f) } as TextMark?
        if (hit != null) editingText = hit else textAt = Offset(p.x, p.y - textPx / 2f)
    }

    private fun eraseAt(s: Offset, touchRadius: Float) {
        val d = doc ?: return
        eraserAt = toImage(s)
        val p = toImage(s)
        val r = touchRadius / scale
        val kept = d.marks.filterNot { Hit.touches(it, p, r) }
        if (kept.size != d.marks.size) doc = Doc(d.bitmap, kept)
    }

    // ---- text ----

    fun finishText(text: String) {
        val d = doc ?: return
        val editing = editingText
        val at = textAt
        val t = text.trimEnd()
        if (editing != null) {
            val marks = if (t.isEmpty()) d.marks.filterNot { it === editing }
            else d.marks.map { if (it === editing) editing.copy(text = t) else it }
            if (t != editing.text) commit(Doc(d.bitmap, marks))
        } else if (at != null && t.isNotEmpty()) {
            commit(Doc(d.bitmap, d.marks + TextMark(at, t, penColor, textPx)))
        }
        textAt = null
        editingText = null
    }

    fun cancelText() { textAt = null; editingText = null }

    // ---- crop ----

    val cropRatios: List<CropRatio>
        get() {
            val d = doc
            val orig = if (d != null) d.bitmap.width.toFloat() / d.bitmap.height else null
            return listOf(
                CropRatio("Free", null), CropRatio("Original", orig), CropRatio("Square", 1f),
                CropRatio("4:3", 4f / 3f), CropRatio("3:4", 3f / 4f), CropRatio("16:9", 16f / 9f), CropRatio("9:16", 9f / 16f),
            )
        }

    private fun fullRect(): Rect {
        val d = doc ?: return Rect.Zero
        return Rect(0f, 0f, d.bitmap.width.toFloat(), d.bitmap.height.toFloat())
    }

    private fun resetCrop() { crop = cropRatio?.let { centered(it) } ?: fullRect() }

    fun setRatio(r: Float?) {
        cropRatio = r
        resetCrop()
    }

    private fun centered(ratio: Float): Rect {
        val f = fullRect()
        val (w, h) = if (f.width / f.height > ratio) f.height * ratio to f.height else f.width to f.width / ratio
        return Rect(Offset(f.center.x - w / 2f, f.center.y - h / 2f), Size(w, h))
    }

    private fun cropGrip(s: Offset, touch: Float): Grip? {
        val c = crop ?: return null
        val tl = toScreen(c.topLeft)
        val br = toScreen(c.bottomRight)
        val r = touch * 1.4f
        fun near(x: Float, y: Float) = abs(s.x - x) <= r && abs(s.y - y) <= r
        if (near(tl.x, tl.y)) return Grip.TL
        if (near(br.x, tl.y)) return Grip.TR
        if (near(tl.x, br.y)) return Grip.BL
        if (near(br.x, br.y)) return Grip.BR
        val inX = s.x > tl.x && s.x < br.x
        val inY = s.y > tl.y && s.y < br.y
        if (cropRatio == null) {
            if (inY && abs(s.x - tl.x) <= r) return Grip.L
            if (inY && abs(s.x - br.x) <= r) return Grip.R
            if (inX && abs(s.y - tl.y) <= r) return Grip.T
            if (inX && abs(s.y - br.y) <= r) return Grip.B
        }
        if (inX && inY) return Grip.Move
        return null
    }

    private fun dragCrop(p: Offset) {
        val g = grip ?: return
        val c0 = gripStartCrop ?: return
        val f = fullRect()
        val minSide = max(16f, 48f / scale)
        val ratio = cropRatio
        crop = when (g) {
            Grip.Move -> {
                val dx = (p.x - start.x).coerceIn(-c0.left, f.right - c0.right)
                val dy = (p.y - start.y).coerceIn(-c0.top, f.bottom - c0.bottom)
                c0.translate(dx, dy)
            }
            Grip.L -> c0.copy(left = p.x.coerceIn(0f, c0.right - minSide))
            Grip.R -> c0.copy(right = p.x.coerceIn(c0.left + minSide, f.right))
            Grip.T -> c0.copy(top = p.y.coerceIn(0f, c0.bottom - minSide))
            Grip.B -> c0.copy(bottom = p.y.coerceIn(c0.top + minSide, f.bottom))
            else -> {
                // Corner: the opposite corner stays put.
                val left = g == Grip.TL || g == Grip.BL
                val top = g == Grip.TL || g == Grip.TR
                val ax = if (left) c0.right else c0.left
                val ay = if (top) c0.bottom else c0.top
                val maxW = if (left) ax else f.right - ax
                val maxH = if (top) ay else f.bottom - ay
                var w = (if (left) ax - p.x else p.x - ax).coerceIn(minSide, maxW)
                var h = (if (top) ay - p.y else p.y - ay).coerceIn(minSide, maxH)
                if (ratio != null) {
                    if (w / h > ratio) w = h * ratio else h = w / ratio
                    if (w > maxW) { w = maxW; h = w / ratio }
                    if (h > maxH) { h = maxH; w = h * ratio }
                }
                Rect(
                    if (left) ax - w else ax, if (top) ay - h else ay,
                    if (left) ax else ax + w, if (top) ay else ay + h,
                )
            }
        }
    }

    fun applyCrop() {
        val d = doc ?: return
        val c = crop ?: return
        val r = Redact.pixelRect(c.left, c.top, c.right, c.bottom, d.bitmap.width, d.bitmap.height)
        if (r.width() < 2 || r.height() < 2) return
        if (r.left == 0 && r.top == 0 && r.width() == d.bitmap.width && r.height() == d.bitmap.height) {
            selectTool(Tool.Pen)
            return
        }
        val cropped = android.graphics.Bitmap.createBitmap(d.bitmap, r.left, r.top, r.width(), r.height())
        val dx = -r.left.toFloat()
        val dy = -r.top.toFloat()
        commit(Doc(cropped, d.marks.map { it.moved(dx, dy) }))
        selectTool(Tool.Pen)
        resetView()
    }
}
