package com.example.campusschedule.importing.ocr

import kotlin.math.abs
import kotlin.math.roundToInt

internal data class HohaiGrid(val columns: List<Int>, val rows: List<Int>) {
    fun cell(day: Int, section: Int) =
        OcrBounds(columns[day], rows[section], columns[day + 1], rows[section + 1])
}

/** Finds the seven day columns and five physical bands, without relying on OCR labels. */
internal fun locateHohaiGrid(width: Int, height: Int, raster: RasterColor): HohaiGrid? {
    if (width < 400 || height < 220) return null
    val margin = (width / 900).coerceIn(2, 5)
    fun light(x: Int, y: Int): Int = raster.colorAt(x, y).let {
        val red = it shr 16 and 255
        val green = it shr 8 and 255
        val blue = it and 255
        if (maxOf(red, green, blue) - minOf(red, green, blue) > 22) -1 else (red + green + blue) / 3
    }
    fun edge(value: Int, a: Int, b: Int) =
        value in 120..244 && maxOf(a, b) >= 248 && maxOf(a, b) - value >= 10

    fun vertical(x: Int, y: Int) = edge(light(x, y), light(x - margin, y), light(x + margin, y))
    val strengths = IntArray(width)
    for (x in margin until width - margin) {
        for (y in 0 until height step 3) if (vertical(x, y)) strengths[x]++
    }
    val candidates = peaks(strengths, (height / 3 * 0.30).roundToInt()).takeStrongest(strengths, 60)
    for (left in candidates) {
        for (right in candidates) {
            val step = (right - left) / 7f
            if (step < width * 0.075f || step > width / 7f) continue
            val tolerance = maxOf(3f, step * 0.025f)
            val columns = (0..7).mapNotNull { index ->
                val expected = left + step * index
                candidates.minByOrNull { abs(it - expected) }?.takeIf { abs(it - expected) <= tolerance }
            }
            if (columns.size != 8 || columns.distinct().size != 8) continue
            // The narrow left-hand label column is a distinguishing part of this template.
            if (candidates.none { (left - it).toFloat() in step * 0.42f..step * 0.82f }) continue

            val centers = columns.zipWithNext { a, b -> (a + b) / 2 }
            val horizontal = IntArray(height)
            for (y in margin until height - margin) {
                for (x in left + margin until right - margin step maxOf(2, (right - left) / 160)) {
                    if (edge(light(x, y), light(x, y - margin), light(x, y + margin))) horizontal[y]++
                }
            }
            val required = ((right - left) / maxOf(2, (right - left) / 160) * 0.75).roundToInt()
            val separators = peaks(horizontal, required)
            val header = separators.firstOrNull { y ->
                centers.count { x -> light(x, y - margin) in 190..240 && light(x, y + margin) >= 248 } >= 5
            } ?: continue
            val rowEdges = separators.filter { it >= header }.take(6).toMutableList()
            if (rowEdges.size == 5) {
                // The browser viewport can clip part of the fifth band.
                val last = (height - 1 downTo rowEdges.last() + 1).firstOrNull { y ->
                    columns.drop(1).dropLast(1).count { vertical(it, y) } >= 4
                }
                if (last != null) rowEdges += last + 1
            }
            if (rowEdges.size != 6 || rowEdges.zipWithNext().any { (a, b) -> b - a < step * 0.20f }) continue
            return HohaiGrid(columns, rowEdges)
        }
    }
    return null
}

private fun peaks(strength: IntArray, threshold: Int): List<Int> {
    val result = mutableListOf<Int>()
    var best = -1
    for (index in strength.indices) {
        if (strength[index] >= threshold) {
            if (best == -1 || strength[index] > strength[best]) best = index
        } else if (best != -1) {
            result += best
            best = -1
        }
    }
    if (best != -1) result += best
    return result
}

private fun List<Int>.takeStrongest(strength: IntArray, count: Int): List<Int> =
    sortedByDescending { strength[it] }.take(count).sorted()
