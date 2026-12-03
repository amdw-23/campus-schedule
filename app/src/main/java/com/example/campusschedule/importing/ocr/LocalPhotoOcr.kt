package com.example.campusschedule.importing.ocr

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

internal class PhotoReadException(message: String) : Exception(message)

internal data class OriginalPhoto(val uri: Uri, val bitmap: Bitmap, val width: Int, val height: Int)

internal data class PhotoRecognition(val parsed: ImageTimetableResult, val rotation: Int)

internal object LocalPhotoOcr {
    fun decode(resolver: ContentResolver, uri: Uri): OriginalPhoto {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val input = resolver.openInputStream(uri) ?: throw PhotoReadException("无法打开图片。")
        input.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth < 1 || bounds.outHeight < 1) throw PhotoReadException("文件不是可读取的图片。")
        if (bounds.outMimeType != "image/jpeg" && bounds.outMimeType != "image/png") {
            throw PhotoReadException("请选择 JPG、JPEG 或 PNG 图片。")
        }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 4600 ||
            (bounds.outWidth.toLong() / sample) * (bounds.outHeight / sample) > 8_000_000L
        ) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw PhotoReadException("图片解码失败，请尝试重新保存为 JPG 或 PNG。")
        val orientation = try {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        }
        return OriginalPhoto(uri, orient(bitmap, orientation), bounds.outWidth, bounds.outHeight)
    }

    suspend fun recognize(source: Bitmap): PhotoRecognition {
        val reader = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        try {
            var best: Attempt? = null
            for (angle in listOf(0, 90, 270, 180)) {
                val rotated = if (angle == 0) source else transform(source, Matrix().apply { setRotate(angle.toFloat()) })
                val pixels = IntArray(rotated.width * rotated.height)
                rotated.getPixels(pixels, 0, rotated.width, 0, 0, rotated.width, rotated.height)
                val grid = locateHohaiGrid(rotated.width, rotated.height, RasterColor { x, y ->
                    pixels[y * rotated.width + x]
                })
                if (grid != null) {
                    val school = parseHohaiImage(rotated, grid, { readPage(reader, rotated) }) { tile ->
                        // ML Kit retains the bitmap until the asynchronous recognition task completes.
                        readPage(reader, tile).lines
                    }
                    if (school != null) return PhotoRecognition(school, angle)
                }
                val page = readPage(reader, rotated)
                val geometry = detectGeometry(page)
                val attempt = Attempt(page, geometry, angle)
                if (best == null || attempt.score > best.score) best = attempt
                if (geometry != null && geometry.headerCount >= 6 && geometry.periods?.anchorCount?.let { it >= 4 } == true) break
            }
            val chosen = checkNotNull(best)
            return PhotoRecognition(parseImageTimetable(chosen.page, chosen.geometry), chosen.rotation)
        } finally {
            reader.close()
        }
    }

    private suspend fun readPage(reader: TextRecognizer, bitmap: Bitmap): OcrPage {
        val text = reader.process(InputImage.fromBitmap(bitmap, 0)).result()
        val lines = text.textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                val rect = line.boundingBox ?: return@mapNotNull null
                val words = line.elements.mapNotNull { element ->
                    element.boundingBox?.let {
                        OcrWord(element.text, OcrBounds(it.left, it.top, it.right, it.bottom))
                    }
                }
                OcrLine(
                    line.text, OcrBounds(rect.left, rect.top, rect.right, rect.bottom),
                    words, line.confidence.takeIf { it > 0f },
                )
            }
        }.take(1600)
        return OcrPage(bitmap.width, bitmap.height, lines, RasterColor(bitmap::getPixel))
    }

    private fun orient(original: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return original
        }
        return transform(original, matrix)
    }

    private fun transform(bitmap: Bitmap, matrix: Matrix): Bitmap =
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)

    private data class Attempt(val page: OcrPage, val geometry: TimetableGeometry?, val rotation: Int) {
        val score: Int get() = (geometry?.headerCount ?: 0) * 12 + (geometry?.periods?.anchorCount ?: 0)
    }
}

private suspend fun <T> Task<T>.result(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
    addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
}
