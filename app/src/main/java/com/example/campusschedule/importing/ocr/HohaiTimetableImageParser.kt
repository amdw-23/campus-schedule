package com.example.campusschedule.importing.ocr

import android.graphics.Bitmap
import com.example.campusschedule.data.DEFAULT_PERIOD_COUNT
import com.example.campusschedule.importing.ImportedTimetable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun parseHohaiImage(
    bitmap: Bitmap,
    grid: HohaiGrid,
    readFullPage: suspend () -> OcrPage,
    readLines: suspend (Bitmap) -> List<OcrLine>,
): ImageTimetableResult? {
    val candidates = mutableListOf<HohaiCourseCandidate>()
    var fullPage: OcrPage? = null
    for (day in 0..6) {
        val recognizedCells = mutableListOf<Pair<HohaiCellImage, HohaiCourseCandidate>>()
        for (section in hohaiSectionPeriods.indices) {
            currentCoroutineContext().ensureActive()
            val bounds = grid.cell(day, section)
            val cell = HohaiCellImage.crop(bitmap, bounds) ?: continue
            val enhanced = cell.render(enhance = true)
            val primary = parseHohaiCell(readLines(enhanced), day, section)
            val chosen = if (primary.isEmpty() || primary.any { it.row.issue != null }) {
                val plain = cell.render(enhance = false)
                val alternative = parseHohaiCell(readLines(plain), day, section)
                if (alternative.size >= primary.size && score(alternative) > score(primary)) alternative else primary
            } else primary
            val spatiallyChecked = if (needsTimeReview(chosen)) {
                val page = fullPage ?: readFullPage().also { fullPage = it }
                val spatial = parseHohaiCell(linesInside(page, bounds), day, section)
                if (spatial.size >= chosen.size && score(spatial) > score(chosen)) spatial else chosen
            } else chosen
            val selected = if (needsTimeReview(spatiallyChecked)) {
                val separate = cell.render(enhance = true, separateLines = true)
                val alternative = parseHohaiCell(readLines(separate), day, section)
                if (alternative.size >= spatiallyChecked.size && score(alternative) > score(spatiallyChecked)) {
                    alternative
                } else spatiallyChecked
            } else spatiallyChecked
            val single = selected.singleOrNull()
            val repeat = if (single != null) recognizedCells.firstOrNull { (earlierCell, earlierCourse) ->
                cell.hasSameTextRaster(earlierCell) && hasSpanningSchedule(earlierCourse, section, single)
            } else null
            if (repeat != null && single != null) {
                val old = repeat.second
                if (score(listOf(single)) > score(listOf(old))) {
                    candidates.remove(old)
                    recognizedCells.remove(repeat)
                    candidates.add(single)
                    recognizedCells.add(cell to single)
                }
            } else {
                candidates += selected
                if (single != null) recognizedCells.add(cell to single)
            }
        }
    }
    // Require structured course text in addition to the raster signature before taking over from the generic parser.
    if (candidates.none { it.explicitPeriods && it.row.course.weekRanges.isNotEmpty() }) return null
    val rows = resolveHohaiCourseGroups(candidates)
    val periodCount = maxOf(DEFAULT_PERIOD_COUNT, rows.maxOf { it.course.endPeriod })
    return ImageTimetableResult(
        ImportedTimetable(null, "河海大学", periodCount, rows),
        "已按河海大学课表识别。请对照原图核对课程与周数。",
    )
}

private fun needsTimeReview(candidates: List<HohaiCourseCandidate>): Boolean =
    candidates.isEmpty() || candidates.any { !it.explicitPeriods || it.row.course.weekRanges.isEmpty() }

private fun hasSpanningSchedule(
    earlier: HohaiCourseCandidate,
    section: Int,
    current: HohaiCourseCandidate,
): Boolean = listOf(earlier, current).any {
    val course = it.row.course
    it.explicitPeriods && course.startPeriod <= hohaiSectionPeriods[earlier.section].last &&
        course.endPeriod >= hohaiSectionPeriods[section].first - 1
}

private fun linesInside(page: OcrPage, cell: OcrBounds): List<OcrLine> =
    page.lines.filter { it.bounds.y >= cell.top && it.bounds.y < cell.bottom }.mapNotNull { line ->
        val words = line.tokens().filter { it.bounds.x >= cell.left && it.bounds.x < cell.right }
        if (words.isEmpty()) return@mapNotNull null
        if (words.size == line.tokens().size) line else line.copy(
            text = words.sortedBy { it.bounds.left }.joinToString("") { it.text },
            words = words,
        )
    }

private fun score(candidates: List<HohaiCourseCandidate>): Int = candidates.sumOf { candidate ->
    val course = candidate.row.course
    10 + (if (course.weekRanges.isEmpty()) 0 else 5) + (if (candidate.explicitPeriods) 5 else 0) +
        (if (course.teacher != null) 2 else 0) + (if (course.location != null) 2 else 0) +
        (if (candidate.row.issue == null) 1 else 0)
}
