package com.example.campusschedule.importing.ocr

import com.example.campusschedule.data.DEFAULT_PERIOD_COUNT
import com.example.campusschedule.data.MAX_PERIOD_COUNT
import kotlin.math.abs

internal data class OcrBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val x: Float get() = (left + right) / 2f
    val y: Float get() = (top + bottom) / 2f
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

internal data class OcrWord(val text: String, val bounds: OcrBounds)

internal data class OcrLine(
    val text: String,
    val bounds: OcrBounds,
    val words: List<OcrWord> = emptyList(),
    val confidence: Float? = null,
) {
    fun tokens() = words.ifEmpty { listOf(OcrWord(text, bounds)) }
}

internal fun interface RasterColor {
    fun colorAt(x: Int, y: Int): Int
}

internal data class OcrPage(
    val width: Int,
    val height: Int,
    val lines: List<OcrLine>,
    val raster: RasterColor? = null,
)

internal data class CourseColumn(val day: Int, val left: Float, val right: Float, val fromHeading: Boolean) {
    val width get() = right - left
}

internal data class PeriodAxis(val firstCenter: Float, val step: Float, val count: Int, val anchorCount: Int) {
    fun boundary(after: Int) = firstCenter + (after - 0.5f) * step
    fun periodAt(y: Float): Int? = ((y - boundary(0)) / step).toInt().plus(1)
        .takeIf { y >= boundary(0) && it in 1..count }
}

internal data class TimetableGeometry(
    val headerBottom: Float,
    val columns: List<CourseColumn>,
    val periods: PeriodAxis?,
    val headerCount: Int,
)

private val weekdayMark = Regex("(?:星期|礼拜|周)([一二三四五六日天1-7])")
private val periodNumber = Regex("(?:第)?([一二三四五六七八九十]{1,3}|[1-9][0-9]?)(?:小?节)?")
private val chineseDays = "一二三四五六日"

internal fun detectGeometry(page: OcrPage): TimetableGeometry? {
    val marks = page.lines.flatMap(::weekdayMarks).sortedBy { it.y }.take(96)
    val candidates = marks.map { center ->
        marks.filter { abs(it.y - center.y) <= maxOf(it.height, center.height) * 0.85f }
            .sortedBy { it.x }.distinctBy { it.number }
    }
    val best = candidates.filter { it.size >= 4 && it.zipWithNext().all { (a, b) -> a.number < b.number } }
        .sortedWith(compareByDescending<List<AxisMark>> { it.size }.thenBy { it.first().y })
        .firstOrNull() ?: return null
    val slopes = best.zipWithNext { a, b -> (b.x - a.x) / (b.number - a.number) }
    val step = slopes.median()
    if (step < page.width / 16f || slopes.any { abs(it - step) > step * 0.34f }) return null
    val origin = best.map { it.x - it.number * step }.median()
    val columns = (1..7).map { day ->
        CourseColumn(day, origin + (day - 0.5f) * step, origin + (day + 0.5f) * step,
            best.any { it.number == day })
    }
    val actualLeft = columns.first().left
    val headerBottom = best.maxOf { it.y + it.height / 2f }
    val rowMarks = page.lines.flatMap { line ->
        line.tokens().mapNotNull { word ->
            if (word.bounds.x >= actualLeft + step * 0.08f ||
                word.bounds.x < actualLeft - step * 1.6f || word.bounds.y <= headerBottom) return@mapNotNull null
            val raw = word.text.replace(" ", "").trim()
            val label = periodNumber.matchEntire(raw)?.groupValues?.get(1) ?: return@mapNotNull null
            val period = label.toIntOrNull() ?: chineseNumber(label) ?: return@mapNotNull null
            if (period !in 1..MAX_PERIOD_COUNT) return@mapNotNull null
            AxisMark(period, word.bounds.x, word.bounds.y, word.bounds.height)
        }
    }.take(80)
    return TimetableGeometry(headerBottom, columns, findPeriods(rowMarks, page.height), best.size)
}

private fun findPeriods(marks: List<AxisMark>, height: Int): PeriodAxis? {
    var best: List<AxisMark> = emptyList()
    var bestError = Float.MAX_VALUE
    for (first in marks) {
        for (second in marks) {
            if (second.number <= first.number || second.y <= first.y) continue
            val step = (second.y - first.y) / (second.number - first.number)
            if (step < 10 || step > height / 3f) continue
            val matches = marks.mapNotNull { mark ->
                val error = abs(mark.y - (first.y + (mark.number - first.number) * step))
                if (error <= step * 0.26f) mark to error else null
            }.sortedBy { it.second }.distinctBy { it.first.number }
            val error = matches.sumOf { it.second.toDouble() }.toFloat()
            if (matches.size > best.size || (matches.size == best.size && error < bestError)) {
                best = matches.map { it.first }.sortedBy { it.number }
                bestError = error
            }
        }
    }
    if (best.size < 3) return null
    val step = best.zipWithNext { a, b -> (b.y - a.y) / (b.number - a.number) }.median()
    val first = best.map { it.y - (it.number - 1) * step }.median()
    return PeriodAxis(first, step, maxOf(DEFAULT_PERIOD_COUNT, best.last().number), best.size)
}

private data class AxisMark(val number: Int, val x: Float, val y: Float, val height: Int)

private fun weekdayMarks(line: OcrLine): List<AxisMark> {
    val text = StringBuilder()
    val xPositions = mutableListOf<Float>()
    for (word in line.tokens().sortedBy { it.bounds.left }) {
        val value = word.text.replace(Regex("""\s+"""), "")
        for ((i, character) in value.withIndex()) {
            text.append(character)
            xPositions.add(word.bounds.left + (word.bounds.right - word.bounds.left) * (i + 0.5f) / value.length)
        }
    }
    return weekdayMark.findAll(text).mapNotNull { match ->
        val value = match.groupValues[1].first()
        val number = value.digitToIntOrNull() ?: if (value == '天') 7 else chineseDays.indexOf(value) + 1
        if (number !in 1..7) return@mapNotNull null
        AxisMark(number, (xPositions[match.range.first] + xPositions[match.range.last]) / 2, line.bounds.y, line.bounds.height)
    }.toList()
}

private fun chineseNumber(value: String): Int? {
    if (value == "十") return 10
    val digits = "零一二三四五六七八九"
    if ('十' !in value) return value.singleOrNull()?.let(digits::indexOf)?.takeIf { it >= 0 }
    val parts = value.split('十')
    if (parts.size != 2) return null
    val tens = if (parts[0].isEmpty()) 1 else parts[0].singleOrNull()?.let(digits::indexOf) ?: return null
    val ones = if (parts[1].isEmpty()) 0 else parts[1].singleOrNull()?.let(digits::indexOf) ?: return null
    return tens * 10 + ones
}

private fun List<Float>.median(): Float = sorted()[size / 2]
