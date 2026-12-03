package com.example.campusschedule.importing.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.createBitmap
import kotlin.math.roundToInt

internal class HohaiCellImage private constructor(
    private val width: Int,
    private val height: Int,
    private val pixels: IntArray,
    private val textHeight: Int,
    private val breaks: List<Int>,
) {
    fun hasSameTextRaster(other: HohaiCellImage): Boolean {
        if (width != other.width || height != other.height) return false
        var either = 0
        var both = 0
        for (index in pixels.indices) {
            val a = luminance(pixels[index]) < 200
            val b = luminance(other.pixels[index]) < 200
            if (a || b) either++
            if (a && b) both++
        }
        return either >= 60 && both.toDouble() / either >= 0.94
    }

    fun render(enhance: Boolean, separateLines: Boolean = false): Bitmap {
        val histogram = IntArray(205)
        if (enhance) for (pixel in pixels) {
            val gray = luminance(pixel)
            if (gray in histogram.indices) histogram[gray]++
        }
        val percentile = histogram.sum() / 6
        var remaining = percentile
        val dark = histogram.indices.firstOrNull { gray ->
            remaining -= histogram[gray]
            histogram[gray] > 0 && remaining <= 0
        }?.coerceIn(55, 160) ?: 130
        val scale = (32f / textHeight).coerceIn(1.25f, 4f)
        val padding = 28
        val lineSpacing = if (separateLines) 9 else 0
        val destination = createBitmap(
            (width * scale).roundToInt() + 2 * padding, (height * scale).roundToInt() + 2 * padding + breaks.size * lineSpacing,
            Bitmap.Config.ARGB_8888,
        )
        val input = if (!enhance) pixels else IntArray(pixels.size) { index ->
            val value = luminance(pixels[index])
            val x = index % width
            val y = index / width
            val average = if (x in 1 until width - 1 && y in 1 until height - 1) {
                (luminance(pixels[index - 1]) + luminance(pixels[index + 1]) +
                    luminance(pixels[index - width]) + luminance(pixels[index + width])) / 4
            } else value
            // Suppress isolated weak noise and boost text edge contrast on a white background.
            val sharpened = if (value > 208 && average > 235) 255 else value + (value - average) / 4
            val gray = ((sharpened - dark) * 255 / (248 - dark)).coerceIn(0, 255)
            0xff000000.toInt() or (gray shl 16) or (gray shl 8) or gray
        }
        val tile = Bitmap.createBitmap(input, width, height, Bitmap.Config.ARGB_8888)
        Canvas(destination).apply {
            drawColor(0xffffffff.toInt())
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            var top = 0
            val segments = if (separateLines) breaks + tile.height else listOf(tile.height)
            for ((index, bottom) in segments.withIndex()) {
                val shift = padding + index * lineSpacing
                drawBitmap(tile, Rect(0, top, tile.width, bottom), Rect(
                    padding, (top * scale).roundToInt() + shift,
                    destination.width - padding, (bottom * scale).roundToInt() + shift,
                ), paint)
                top = bottom
            }
        }
        tile.recycle()
        return destination
    }

    companion object {
        fun crop(bitmap: Bitmap, cell: OcrBounds): HohaiCellImage? {
            val inset = ((cell.right - cell.left) / 80).coerceIn(2, 6)
            val width = cell.right - cell.left - 2 * inset
            val height = cell.bottom - cell.top - inset
            if (width < 1 || height < 1) return null
            val raw = IntArray(width * height)
            bitmap.getPixels(raw, 0, width, cell.left + inset, cell.top + 1, width, height)
            val active = BooleanArray(height)
            var firstX = width
            var lastX = -1
            for (y in 0 until height) {
                var count = 0
                for (x in 0 until width) {
                    if (luminance(raw[y * width + x]) >= 213) continue
                    count++
                    firstX = minOf(firstX, x)
                    lastX = maxOf(lastX, x)
                }
                active[y] = count >= 3 && count < width * 0.90
            }
            val firstY = active.indexOfFirst { it }
            val lastY = active.indexOfLast { it }
            if (firstY < 0 || lastY - firstY < 5 || lastX - firstX < 4) return null
            val strokes = mutableListOf<Int>()
            var run = 0
            for (y in firstY..lastY + 1) {
                if (y <= lastY && active[y]) run++ else {
                    if (run >= 4) strokes.add(run)
                    run = 0
                }
            }
            // Very compact lines can touch and appear as one thick raster run.
            val typicalHeight = (width / 22).coerceAtLeast(7)
            val textHeight = strokes.sorted().getOrElse(strokes.size / 2) { typicalHeight }
                .coerceAtMost(typicalHeight)
            val left = (firstX - 2).coerceAtLeast(0)
            val top = (firstY - 1).coerceAtLeast(0)
            val croppedWidth = (lastX + 3).coerceAtMost(width) - left
            val croppedHeight = (lastY + 2).coerceAtMost(height) - top
            val pixels = IntArray(croppedWidth * croppedHeight) { i ->
                raw[(top + i / croppedWidth) * width + left + i % croppedWidth]
            }
            val breaks = (firstY + 2 until lastY).filter { y ->
                !active[y] && !active[y - 1] && active[y - 2]
            }.map { it - top }
            return HohaiCellImage(croppedWidth, croppedHeight, pixels, textHeight, breaks)
        }
    }
}

private fun luminance(pixel: Int) =
    ((pixel shr 16 and 255) * 77 + (pixel shr 8 and 255) * 150 + (pixel and 255) * 29) shr 8
