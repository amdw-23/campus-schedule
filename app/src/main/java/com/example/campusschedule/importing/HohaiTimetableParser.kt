package com.example.campusschedule.importing

import com.example.campusschedule.data.CourseColor
import com.example.campusschedule.data.CourseWeekRange
import com.example.campusschedule.data.DEFAULT_PERIOD_COUNT
import com.example.campusschedule.data.MAX_PERIOD_COUNT
import com.example.campusschedule.data.MAX_TEACHING_WEEKS
import com.example.campusschedule.data.ScheduledCourse
import com.example.campusschedule.data.WeekPattern
import java.time.DayOfWeek

internal const val MAX_IMPORT_ROWS = 256

internal data class ImportRow(
    val source: String,
    val original: String,
    val course: ScheduledCourse,
    val missingDay: Boolean = false,
    val issue: String? = null,
    val included: Boolean = true,
    val warnings: List<String> = emptyList(),
)

internal data class ImportedTimetable(
    val academicTerm: String?,
    val school: String?,
    val periodCount: Int,
    val rows: List<ImportRow>,
) {
    val largestWeek: Int? get() = rows.filter { it.included }.flatMap { it.course.weekRanges }
        .maxOfOrNull { it.endWeek }?.takeIf { it in 1..MAX_TEACHING_WEEKS }
}

private val termRegex = Regex("""学年学期\s*[：:]\s*(\d{4}\s*[-－–—]\s*\d{4}\s*[-－–—]\s*\d+)""")
private val weekdayRegex = Regex("""(?:星期|周)([一二三四五六日天])""")
private val blockLabel = Regex("""第[一二三四五六七八九十]+大节""")
private val periodMarker = Regex("""\[(\d{1,2})(?:\s*-\s*(\d{1,2}))?\s*节]""")
private val weekMarker = Regex("""(?:\(\[?(单周?|双周?|每周|周)]?\)|\[(单周?|双周?|每周|周)]|(单周|双周|每周|周))$""")
private val weekRange = Regex("""(\d{1,2})(?:-(\d{1,2}))?""")
private val sectionEnd = Regex("""(\d{1,2})\s*小节""")

internal fun parseHohaiTimetable(grids: List<ExcelGrid>): ImportedTimetable {
    val candidates = grids.mapNotNull { sheet ->
        val byRow = sheet.cells.groupBy { it.row }
        val header = byRow.entries.firstOrNull { (row, cells) ->
            row < 20 && cells.mapNotNull { weekday(it.text) }.toSet().size == 7
        } ?: return@mapNotNull null
        val headings = sheet.cells.filter { it.row < header.key }
        if (headings.none { "河海大学" in it.text }) return@mapNotNull null
        Triple(sheet, header, headings)
    }
    if (candidates.isEmpty()) throw WorkbookImportException("未找到河海大学课表标题及完整的星期一至星期日表头。")
    if (candidates.size > 1) throw WorkbookImportException("发现多张河海大学课表，请将要导入的学期另存为单张工作表。")
    val (sheet, header, headings) = candidates.single()
    val days = header.value.mapNotNull { cell -> weekday(cell.text)?.let { cell.column to it } }.toMap()
    if (days.size != 7) throw WorkbookImportException("星期表头包含重复列，请检查原表。")
    val firstDayColumn = days.keys.min()
    val scheduleRows = sheet.cells.filter {
        it.row > header.key && it.column < firstDayColumn && blockLabel.matches(it.text.trim())
    }.map { it.row }.toSet()
    if (scheduleRows.isEmpty()) throw WorkbookImportException("已识别星期表头，但没有找到大节行。")
    val term = headings.asSequence().mapNotNull { termRegex.find(it.text)?.groupValues?.get(1) }
        .firstOrNull()?.replace(Regex("""\s+"""), "")?.let(::normalize)
    val rows = mutableListOf<ImportRow>()
    for (cell in sheet.cells.sortedWith(compareBy(GridCell::row, GridCell::column))) {
        val day = days[cell.column]
        if (cell.row in scheduleRows && day != null) {
            val blocks = splitBlocks(cell.text)
            blocks.forEachIndexed { index, block ->
                val source = "${sheet.name}!${cell.address}" + if (blocks.size > 1) " · ${index + 1}" else ""
                rows.add(parseBlock(source, block, day))
            }
        } else if (cell.row > scheduleRows.max() && cell.text.trim().startsWith("备注")) {
            val body = cell.text.trim().substringAfter('：', cell.text.trim().substringAfter(':', "")).trim()
            if (body.isNotBlank()) rows.add(ImportRow(
                source = "${sheet.name}!${cell.address}",
                original = cell.text.trim(),
                course = draftCourse(),
                missingDay = true,
                issue = "底部备注缺少星期和节次，请补全或跳过。",
                included = false,
            ))
        }
        if (rows.size > MAX_IMPORT_ROWS) throw WorkbookImportException("识别项目超过 $MAX_IMPORT_ROWS 条。")
    }
    if (rows.isEmpty()) throw WorkbookImportException("表头有效，但没有找到课程内容。")
    val declaredPeriods = headings.flatMap { sectionEnd.findAll(normalize(it.text)).toList() }
        .maxOfOrNull { it.groupValues[1].toInt() } ?: DEFAULT_PERIOD_COUNT
    val largestValidPeriod = rows.map { it.course.endPeriod }.filter { it in 1..MAX_PERIOD_COUNT }.maxOrNull() ?: 0
    val periodCount = maxOf(DEFAULT_PERIOD_COUNT, declaredPeriods, largestValidPeriod)
    if (periodCount > MAX_PERIOD_COUNT) throw WorkbookImportException("该课表包含超过 $MAX_PERIOD_COUNT 的节次。")
    return ImportedTimetable(term, "河海大学", periodCount, rows)
}

private fun weekday(raw: String): DayOfWeek? = when (weekdayRegex.matchEntire(raw.trim())?.groupValues?.get(1)) {
    "一" -> DayOfWeek.MONDAY
    "二" -> DayOfWeek.TUESDAY
    "三" -> DayOfWeek.WEDNESDAY
    "四" -> DayOfWeek.THURSDAY
    "五" -> DayOfWeek.FRIDAY
    "六" -> DayOfWeek.SATURDAY
    "日", "天" -> DayOfWeek.SUNDAY
    else -> null
}

private fun splitBlocks(text: String): List<String> {
    val lines = text.trim().lines()
    val markers = lines.indices.filter { periodMarker.containsMatchIn(normalize(lines[it])) }
    if (markers.size < 2) return listOf(text.trim())
    val boundaries = markers.zipWithNext().map { (previous, next) ->
        (previous + 1 until next).lastOrNull {
            lines[it].isBlank() && lines.subList(it + 1, next).any(String::isNotBlank)
        } ?: return listOf(text.trim())
    }
    return (listOf(-1) + boundaries + lines.size).zipWithNext().map { (start, end) ->
        lines.subList(start + 1, end).joinToString("\n").trim()
    }
}

private fun parseBlock(source: String, text: String, day: DayOfWeek): ImportRow {
    val lines = text.lines().map(String::trim).filter(String::isNotBlank)
    val marks = lines.mapIndexedNotNull { index, line ->
        periodMarker.find(normalize(line))?.let { index to it }
    }
    val (index, period) = marks.singleOrNull() ?: return ImportRow(
        source, text, draftCourse(day).copy(name = lines.firstOrNull().orEmpty()),
        issue = if (marks.size > 1) "同格多条课程的边界不清晰，请拆分核对。" else "没有找到形如 [1-2节] 的节次。",
    )
    val schedule = normalize(lines[index])
    val weeks = parseWeekRanges(schedule.substring(0, period.range.first))
    val start = period.groupValues[1].toInt()
    val end = period.groupValues[2].toIntOrNull() ?: start
    val location = lines.drop(index + 1).joinToString(" ").ifBlank { null }
    val issue = when {
        index == 0 -> "缺少课程名称。"
        index > 2 -> "课程名称和教师分行不明确，请核对。"
        schedule.substring(period.range.last + 1).isNotBlank() -> "节次之后有额外文本，请核对。"
        start !in 1..MAX_PERIOD_COUNT || end !in start..MAX_PERIOD_COUNT -> "节次范围无法使用，请核对。"
        weeks == null -> "周数或单双周格式无法识别，请核对。"
        else -> null
    }
    val course = draftCourse(day).copy(
        name = lines.take(index).firstOrNull().orEmpty(),
        teacher = lines.take(index).drop(1).joinToString(" / ").ifBlank { null },
        location = location,
        startPeriod = start,
        endPeriod = end,
        weekRanges = weeks.orEmpty(),
    )
    return ImportRow(source, text, course, issue = issue)
}

internal fun draftCourse(day: DayOfWeek = DayOfWeek.MONDAY) = ScheduledCourse(
    semesterId = "", name = "", teacher = null, location = null, day = day,
    startPeriod = 0, endPeriod = 0, weekRanges = emptyList(), color = CourseColor.Blue,
)

internal fun parseWeekRanges(raw: String): List<CourseWeekRange>? {
    val parts = normalize(raw).replace(Regex("""\s+"""), "").split(',')
    val markers = parts.map { weekMarker.find(it) }
    val shared = if (markers.dropLast(1).all { it == null }) markers.last() else null
    val ranges = parts.mapIndexedNotNull { index, part ->
        val marker = markers[index]
        val range = weekRange.matchEntire(marker?.let { part.substring(0, it.range.first) } ?: part) ?: return null
        val start = range.groupValues[1].toInt()
        val end = range.groupValues[2].toIntOrNull() ?: start
        val label = (marker ?: shared)?.groupValues?.drop(1)?.firstOrNull(String::isNotEmpty)
        val pattern = when (label?.firstOrNull()) {
            '单' -> WeekPattern.Odd
            '双' -> WeekPattern.Even
            else -> WeekPattern.Every
        }
        if (start !in 1..MAX_TEACHING_WEEKS || end !in start..MAX_TEACHING_WEEKS) return null
        if ((start..end).none(pattern::includes)) {
            if (shared != null && parts.size > 1) return@mapIndexedNotNull null
            return null
        }
        CourseWeekRange(start, end, pattern)
    }
    return ranges.takeIf { it.isNotEmpty() }
}

private fun normalize(text: String): String = text
    .replace('［', '[').replace('］', ']')
    .replace('（', '(').replace('）', ')')
    .replace('，', ',').replace('、', ',')
    .replace('－', '-').replace('–', '-').replace('—', '-')
