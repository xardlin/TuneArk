package com.savewave.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import com.savewave.app.data.AtomicFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Stores, downscales, and loads user-selected custom background images in app-private storage. */
class CustomBackgroundStorage(private val filesDir: File) {

    private val bgDir: File = File(filesDir, "backgrounds").apply { mkdirs() }
    private val seq = AtomicInteger(0)

    fun saveFromUri(context: Context, uri: Uri, maxEdgePx: Int = 1440): Result<String> = runCatching {
        val decoded = decodeScaledBitmap(context, uri, maxEdgePx)
            ?: error("Не удалось прочитать выбранное изображение")
        try {
            val out = ByteArrayOutputStream()
            val ok = decoded.compress(Bitmap.CompressFormat.JPEG, 88, out)
            require(ok && out.size() > 0) { "Не удалось сохранить изображение" }
            val dest = saveEncodedJpeg(out.toByteArray())
            dest.absolutePath
        } finally {
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    internal fun saveEncodedJpeg(bytes: ByteArray): File {
        bgDir.mkdirs()
        val dest = File(bgDir, "custom_bg_${System.currentTimeMillis()}_${seq.incrementAndGet()}.jpg")
        AtomicFiles.writeBytesAtomic(dest, bytes, sync = false)
        return dest
    }

    fun pruneUnused(activePath: String?) {
        val activeCanonical = activePath?.let { runCatching { File(it).canonicalPath }.getOrNull() }
        bgDir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val canon = runCatching { file.canonicalPath }.getOrNull()
            if (canon != null && canon != activeCanonical) {
                runCatching { file.delete() }
            }
        }
    }

    companion object {
        fun resolveExistingPath(path: String?): String? {
            if (path.isNullOrBlank()) return null
            val f = File(path)
            return if (f.isFile && f.length() > 0L) f.absolutePath else null
        }

        fun loadBitmap(path: String?, maxEdgePx: Int = 1440): Bitmap? {
            val validPath = resolveExistingPath(path) ?: return null
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(validPath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeFile(validPath, opts)
            }.getOrNull()
        }

        private fun decodeScaledBitmap(context: Context, uri: Uri, maxEdgePx: Int): Bitmap? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return runCatching {
                    val source = ImageDecoder.createSource(context.contentResolver, uri)
                    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val w = info.size.width
                        val h = info.size.height
                        if (w > 0 && h > 0) {
                            val sample = calculateInSampleSize(w, h, maxEdgePx)
                            if (sample > 1) decoder.setTargetSampleSize(sample)
                        }
                    }
                }.getOrNull()
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { inp ->
                BitmapFactory.decodeStream(inp, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val rawBitmap = context.contentResolver.openInputStream(uri)?.use { inp ->
                BitmapFactory.decodeStream(inp, null, opts)
            } ?: return null
            val orientation = runCatching {
                context.contentResolver.openInputStream(uri)?.use { inp ->
                    ExifInterface(inp).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                }
            }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
            return applyExifOrientation(rawBitmap, orientation)
        }

        private fun applyExifOrientation(src: Bitmap, orientation: Int): Bitmap {
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
                else -> return src
            }
            val rotated = runCatching {
                Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
            }.getOrNull() ?: return src
            if (rotated !== src && !src.isRecycled) src.recycle()
            return rotated
        }

        private fun calculateInSampleSize(width: Int, height: Int, maxEdgePx: Int): Int {
            val maxDim = maxOf(width, height)
            var sample = 1
            while ((maxDim / sample) > maxEdgePx) {
                sample *= 2
            }
            return sample.coerceAtLeast(1)
        }
    }
}
