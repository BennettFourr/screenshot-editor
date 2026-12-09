package io.github.screenshoteditor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

enum class OutFormat(val mime: String, val ext: String) { Png("image/png", "png"), Jpeg("image/jpeg", "jpg") }

class Loaded(val bitmap: Bitmap, val format: OutFormat)

object ImageIO {
    /** Images bigger than this are scaled down on open to keep memory (and undo history) in check. */
    private const val MAX_PIXELS = 24_000_000L
    const val ALBUM = "Screenshots edited"
    private const val AUTHORITY = "io.github.screenshoteditor.files"

    fun load(ctx: Context, uri: Uri): Loaded {
        var mime: String? = null
        val src = ImageDecoder.createSource(ctx.contentResolver, uri)
        val decoded = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            mime = info.mimeType
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val px = info.size.width.toLong() * info.size.height
            if (px > MAX_PIXELS) {
                val s = sqrt(MAX_PIXELS.toDouble() / px)
                decoder.setTargetSize((info.size.width * s).toInt(), (info.size.height * s).toInt())
            }
        }
        // ImageDecoder already applied any EXIF rotation. Normalise to plain 8-bit ARGB in sRGB.
        val bmp = Render.flatten(Doc(decoded, emptyList()))
        if (bmp !== decoded) decoded.recycle()
        // Keep screenshots lossless; photos go back out as JPEG so files stay a sensible size.
        val fmt = when (mime) {
            "image/jpeg", "image/heic", "image/heif", "image/avif" -> OutFormat.Jpeg
            else -> OutFormat.Png
        }
        return Loaded(bmp, fmt)
    }

    /** Encodes freshly from pixels: no EXIF, GPS, camera or other metadata from the original is carried over. */
    fun encode(bmp: Bitmap, fmt: OutFormat): ByteArray {
        val out = ByteArrayOutputStream()
        when (fmt) {
            OutFormat.Png -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            OutFormat.Jpeg -> bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
        }
        return out.toByteArray()
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /** Saves a new image to Pictures/Screenshots edited. Writing its own new files needs no storage permission. */
    fun saveToGallery(ctx: Context, bmp: Bitmap, fmt: OutFormat): String {
        val bytes = encode(bmp, fmt)
        val name = "Screenshot_edited_${stamp()}.${fmt.ext}"
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, fmt.mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: error("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)!!.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return name
    }

    /** Writes the image to the app cache and returns a content:// URI that other apps can be granted. */
    fun cacheForSharing(ctx: Context, bmp: Bitmap, fmt: OutFormat): Uri {
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "Screenshot_edited_${stamp()}_${System.nanoTime() % 1000}.${fmt.ext}")
        file.writeBytes(encode(bmp, fmt))
        return FileProvider.getUriForFile(ctx, AUTHORITY, file)
    }

    /** Shared and copied files only need to live long enough to be pasted or sent. */
    fun cleanCache(ctx: Context) {
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        File(ctx.cacheDir, "exports").listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
    }
}
