package com.example.campusschedule.importing.ocr

import com.example.campusschedule.data.CourseWeekRange
import com.example.campusschedule.data.DEFAULT_PERIOD_COUNT
import com.example.campusschedule.data.MAX_PERIOD_COUNT
import com.example.campusschedule.importing.ImportRow
import com.example.campusschedule.importing.ImportedTimetable
import com.example.campusschedule.importing.MAX_IMPORT_ROWS
import com.example.campusschedule.importing.draftCourse
import com.example.campusschedule.importing.parseWeekRanges
import java.time.DayOfWeek
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class ImageTimetableResult(val timetable: ImportedTimetable, val message: String?)

private val weekdays = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
private val periodPattern = Regex("""(?:第\s*|\[\s*|节次\s*:\s*)?(\d{1,2})(?:\s*-\s*(\d{1,2}))?\s*节\]?""")
private val labelledPeriod = Regex("""^节次\s*:\s*(\d{1,2})(?:\s*-\s*(\d{1,2}))?$""")
private val weekLabel = Regex("""^(?:上课周数?|周次|教学周)\s*:\s*""")
private val weekText = Regex("""(?:第)?(\d{1,2}(?:-\d{1,2})?(?:,\d{1,2}(?:-\d{1,2})?)*)(?:周(?:\(?[单双]周?\)?)?|\(\[?(?:[单双]周?|每周|周)\]?\)|\[(?:[单双]周?|每周|周)])""")
private val teacherLabel = Regex("""^(?:任课教师|教师|敦师|教帅|老师)\s*[: ]\s*""")
private val inlineMetadata = Regex("""(?:任课教师|教师|敦师|教帅|老师|上课地点|地点|教室|周次|上课周数)\s*:""")
private val fuzzyPeriodMarker = Regex("""^\[\s*\d{1,2}(?:\s*-\s*\d{1,3})?\s*[^\d\s]?\]$""")
private val placeLabel = Regex("""^(?:上课地点|地点|教室)\s*[: ]\s*""")
private val nameLabel = Regex("""^(?:课程名称|课程)\s*[: ]\s*""")
private val possibleRoom = Regex("""(?:教学楼|实验楼|综合楼|教室|实训楼|北教|南教|体育馆|校区|实验室|[A-Z][0-9]{2,4}\b)""")
private val possibleTeacher = Regex("""[\u4e00-\u9fff]{2,4}(?:[,、/][\u4e00-\u9fff]{2,4})*""")

internal fun parseImageTimetable(page: OcrPage, geometry: TimetableGeometry? = detectGeometry(page)): ImageTimetableResult {
    if (geometry == null) {
        val message = if (page.lines.isEmpty()) "没有读到文字。请换用清晰、完整的课表截图，或查看原图后手动补录。"
            else "未能定位星期表头。请换用包含完整表头的截图，或查看原图后手动补录。"
        return ImageTimetableResult(ImportedTimetable(null, null, DEFAULT_PERIOD_COUNT, emptyList()), message)
    }

    val axis = geometry.periods
    val rows = mutableListOf<ImportRow>()
    for (column in geometry.columns) {
        val fragments = sliceColumn(page, geometry, column)
        val groups = groupCells(fragments, page, column, axis)
        for (cell in groups) {
            splitCourseBlocks(cell.lines).forEachIndexed { index, block ->
                if (rows.size < MAX_IMPORT_ROWS) rows.add(parseCourse(block, column, cell.span, axis, index))
            }
        }
    }
    val count = maxOf(DEFAULT_PERIOD_COUNT, axis?.count ?: 0, rows.maxOfOrNull { it.course.endPeriod } ?: 0)
    val message = when {
        rows.isEmpty() -> "已定位表头，但没有提取到课程。可以查看原图后手动补录。"
        axis == null -> "节次列未能定位，请核对每门课程的节次。"
        geometry.headerCount < 7 -> "部分星期列由附近表头推算，请核对标记项。"
        rows.size == MAX_IMPORT_ROWS -> "预览最多保留 $MAX_IMPORT_ROWS 条，请核对是否有遗漏。"
        else -> null
    }
    return ImageTimetableResult(ImportedTimetable(null, null, count, rows), message)
}

private fun sliceColumn(page: OcrPage, geometry: TimetableGeometry, column: CourseColumn): List<OcrLine> {
    val top = geometry.periods?.boundary(0) ?: geometry.headerBottom
    val bottom = geometry.periods?.let { it.boundary(it.count) } ?: page.height.toFloat()
    return page.lines.mapNotNull { line ->
        if (line.bounds.y <= maxOf(top, geometry.headerBottom) || line.bounds.y >= bottom) return@mapNotNull null
        val words = line.tokens().filter { it.bounds.x >= column.left && it.bounds.x < column.right }
            .sortedBy { it.bounds.left }
        if (words.isEmpty()) return@mapNotNull null
        val completeLine = line.bounds.left >= column.left && line.bounds.right <= column.right &&
            words.size == line.tokens().size
        val text = if (completeLine) line.text.trim() else buildString {
            for ((index, word) in words.withIndex()) {
                if (index > 0 && word.bounds.left - words[index - 1].bounds.right >= line.bounds.height * 0.23f) append(' ')
                append(word.text)
            }
        }.trim()
        if (text.isBlank()) return@mapNotNull null
        val bounds = OcrBounds(
            words.minOf { it.bounds.left }, words.minOf { it.bounds.top },
            words.maxOf { it.bounds.right }, words.maxOf { it.bounds.bottom },
        )
        OcrLine(text, bounds, confidence = line.confidence)
    }.sortedBy { it.bounds.y }
}

private data class GridSpan(val start: Int, val end: Int, val certain: Boolean)
private data class CourseCell(val span: GridSpan?, val lines: MutableList<OcrLine>)

private fun groupCells(
    lines: List<OcrLine>,
    page: OcrPage,
    column: CourseColumn,
    axis: PeriodAxis?,
): List<CourseCell> {
    val groups = mutableListOf<CourseCell>()
    val spans = mutableMapOf<Int, GridSpan>()
    val evaluated = mutableSetOf<Int>()
    for (line in lines) {
        val period = axis?.periodAt(line.bounds.y)
        if (period != null && evaluated.add(period)) {
            findSpan(page, column, axis, period)?.let { spans[period] = it }
        }
        val detected = period?.let(spans::get)
        val previous = groups.lastOrNull()
        val lastLine = previous?.lines?.last()
        val gap = if (lastLine == null) Float.MAX_VALUE else line.bounds.y - lastLine.bounds.y
        val sameBox = detected != null && detected == previous?.span
        val previousSpan = previous?.span
        val withinPreviousSpan = previousSpan != null && period != null && period in previousSpan.start..previousSpan.end
        val closeWithoutBoundary = detected == null && (previousSpan?.certain != true || withinPreviousSpan) &&
            lastLine != null && gap <= maxOf(lastLine.bounds.height, line.bounds.height) * 2.1f
        if (previous != null && (sameBox || closeWithoutBoundary)) {
            previous.lines.add(line)
        } else {
            groups.add(CourseCell(detected ?: period?.let { GridSpan(it, it, false) }, mutableListOf(line)))
        }
    }
    return groups
}

private fun findSpan(page: OcrPage, column: CourseColumn, axis: PeriodAxis, period: Int): GridSpan? {
    val raster = page.raster ?: return null
    val sampleX = listOf(0.065f, 0.095f, 0.17f, 0.32f, 0.61f, 0.83f, 0.905f, 0.935f)
        .map { (column.left + column.width * it).roundToInt().coerceIn(0, page.width - 1) }
    fun colorsAt(y: Float): List<Int> = sampleX.map { raster.colorAt(it, y.roundToInt().coerceIn(0, page.height - 1)) }
    fun rowColors(row: Int): List<Int> {
        val center = axis.boundary(row - 1) + axis.step / 2
        return (-2..2).flatMap { colorsAt(center + it * axis.step * 0.10f) }
    }
    val center = rowColors(period)
    val fill = center.firstOrNull { color ->
        vivid(color) && center.count { closeColor(color, it) } >= center.size * 0.55f
    }
    if (fill != null) {
        fun continues(after: Int, next: Int): Boolean {
            val nextColor = rowColors(next)
            if (nextColor.count { closeColor(fill, it) } < nextColor.size * 0.55f) return false
            return (-5..5).none { offset ->
                val scan = colorsAt(axis.boundary(after) + offset * axis.step * 0.024f)
                scan.count { brightness(it) >= 235 && !closeColor(fill, it) } >= 6
            }
        }
        var first = period
        var last = period
        while (first > 1 && continues(first - 1, first - 1)) first--
        while (last < axis.count && continues(last, last + 1)) last++
        return GridSpan(first, last, true)
    }

    fun rule(after: Int): Boolean {
        val y = axis.boundary(after)
        val before = colorsAt(y - axis.step * 0.20f)
        val afterColors = colorsAt(y + axis.step * 0.20f)
        return (-4..4).any { offset ->
            val line = colorsAt(y + offset * axis.step * 0.023f)
            line.indices.count { i ->
                brightness(line[i]) + 28 < minOf(brightness(before[i]), brightness(afterColors[i]))
            } >= 6
        }
    }
    val top = (period - 1 downTo maxOf(0, period - 5)).firstOrNull(::rule)
    val bottom = (period..minOf(axis.count, period + 4)).firstOrNull(::rule)
    return if (top != null && bottom != null) GridSpan(top + 1, bottom, true) else null
}

private fun channels(color: Int) = intArrayOf(color ushr 16 and 255, color ushr 8 and 255, color and 255)

private fun vivid(color: Int): Boolean {
    val rgb = channels(color)
    return rgb.max() - rgb.min() >= 24 && rgb.min() >= 95
}

private fun closeColor(a: Int, b: Int): Boolean {
    val left = channels(a)
    val right = channels(b)
    return left.indices.all { abs(left[it] - right[it]) <= 14 }
}

private fun brightness(color: Int) = channels(color).sum() / 3

private fun splitCourseBlocks(lines: List<OcrLine>): List<List<OcrLine>> {
    val blocks = mutableListOf<MutableList<OcrLine>>()
    var hasSchedule = false
    for (line in lines) {
        val normalized = normalize(line.text)
        val explicitCourse = nameLabel.containsMatchIn(normalized)
        val looksLikeName = !isMetadata(normalized)
        val previous = blocks.lastOrNull()
        val gap = previous?.lastOrNull()?.let { line.bounds.y - it.bounds.y } ?: 0f
        val scheduleComplete = previous?.any { weekPart(normalize(it.text)) != null } == true
        val split = previous == null || (explicitCourse && previous.isNotEmpty()) ||
            (looksLikeName && hasSchedule && scheduleComplete && gap > line.bounds.height * 1.45f)
        if (split) {
            blocks.add(mutableListOf())
            hasSchedule = false
        }
        blocks.last().add(line)
        if (readPeriods(normalized) != null || weekPart(normalized) != null) hasSchedule = true
    }
    return blocks
}

private fun isMetadata(text: String): Boolean = readPeriods(text) != null || weekPart(text) != null ||
    teacherLabel.containsMatchIn(text) || placeLabel.containsMatchIn(text) || possibleRoom.containsMatchIn(text)

private fun parseCourse(
    lines: List<OcrLine>,
    column: CourseColumn,
    span: GridSpan?,
    axis: PeriodAxis?,
    index: Int,
): ImportRow {
    val names = mutableListOf<String>()
    val teachers = mutableListOf<String>()
    val rooms = mutableListOf<String>()
    val weekRanges = mutableListOf<CourseWeekRange>()
    val explicitPeriods = mutableListOf<IntRange>()
    val issues = linkedSetOf<String>()
    for (line in lines.flatMap(::splitInlineMetadata)) {
        val text = normalize(line.text)
        val periods = readPeriods(text)
        val week = weekPart(text)
        if (periods != null) explicitPeriods.add(periods)
        if (week != null) {
            val ranges = parseWeekRanges(week)
            if (ranges == null) issues.add("周数格式不明确") else weekRanges.addAll(ranges)
        }
        when {
            teacherLabel.containsMatchIn(text) -> teachers.add(text.replaceFirst(teacherLabel, "").trim())
            placeLabel.containsMatchIn(text) -> rooms.add(text.replaceFirst(placeLabel, "").trim())
            nameLabel.containsMatchIn(text) -> names.add(text.replaceFirst(nameLabel, "").trim())
            periods != null || week != null -> Unit
            fuzzyPeriodMarker.matches(text) -> issues.add("节次行文字待核对")
            possibleRoom.containsMatchIn(text) && names.isNotEmpty() -> rooms.add(text)
            else -> names.add(text)
        }
        if ((line.confidence ?: 1f) < 0.58f) issues.add("部分文字置信度低")
    }
    if (teachers.isEmpty() && names.size >= 2 && weekRanges.isNotEmpty() &&
        possibleTeacher.matches(names.last().replace(" ", ""))) {
        teachers.add(names.removeAt(names.lastIndex))
        issues.add("请核对无标签的教师姓名")
    }
    val explicit = explicitPeriods.distinct().singleOrNull()
    if (explicitPeriods.distinct().size > 1) issues.add("有多个节次标记")
    if (explicit != null && span?.certain == true && explicit != span.start..span.end) issues.add("节次标记与色块或表格边界不一致")
    if (explicit == null && span?.certain != true) issues.add("缺少可靠的节次边界")
    if (axis == null && explicit == null) issues.add("无法定位节次列")
    if (!column.fromHeading) issues.add("星期由相邻列推算")
    val name = buildString {
        for (part in names.filter(String::isNotBlank)) {
            if (lastOrNull()?.isAsciiWord() == true && part.first().isAsciiWord()) append(' ')
            append(part)
        }
    }
    val teacher = teachers.filter(String::isNotBlank).distinct().joinToString("、").ifEmpty { null }
    val room = rooms.filter(String::isNotBlank).distinct().joinToString(" ").ifEmpty { null }
    if (name.isBlank()) issues.add("缺少课程名称")
    if (weekRanges.isEmpty()) issues.add("缺少周数")
    if (teacher == null) issues.add("未识别教师")
    if (room == null) issues.add("未识别地点")
    val start = explicit?.first ?: span?.start ?: 0
    val end = explicit?.last ?: span?.end ?: 0
    val location = weekdays[column.day - 1] + if (start > 0) " · 第 $start 节附近" else ""
    return ImportRow(
        source = "图片 $location" + if (index > 0) " · 第 ${index + 1} 项" else "",
        original = lines.joinToString("\n") { it.text },
        course = draftCourse(DayOfWeek.of(column.day)).copy(
            name = name, teacher = teacher, location = room,
            startPeriod = start, endPeriod = end, weekRanges = weekRanges.distinct(),
        ),
        issue = issues.takeIf { it.isNotEmpty() }?.joinToString("；"),
    )
}

private fun splitInlineMetadata(line: OcrLine): List<OcrLine> {
    val text = normalize(line.text)
    val boundaries = inlineMetadata.findAll(text).map { it.range.first }.filter { it > 0 }.toList()
    if (boundaries.isEmpty()) return listOf(line)
    return (listOf(0) + boundaries + text.length).zipWithNext().map { (start, end) ->
        line.copy(text = text.substring(start, end).trim())
    }
}

private fun readPeriods(text: String): IntRange? {
    val match = periodPattern.find(text) ?: labelledPeriod.find(text) ?: return null
    val start = match.groupValues[1].toInt()
    val end = match.groupValues[2].toIntOrNull() ?: start
    return (start..end).takeIf { start in 1..MAX_PERIOD_COUNT && end in start..MAX_PERIOD_COUNT }
}

private fun weekPart(text: String): String? {
    val withoutPeriods = periodPattern.replace(text, "").replace(Regex("""\s+"""), "")
    if (weekLabel.containsMatchIn(withoutPeriods)) {
        return withoutPeriods.replaceFirst(weekLabel, "").removePrefix("第")
            .replace(Regex("""周(?=\([单双])"""), "")
    }
    val match = weekText.find(withoutPeriods) ?: return null
    val token = match.value.removePrefix("第")
    val explicitParity = when {
        "单" in token -> "(单)"
        "双" in token -> "(双)"
        else -> ""
    }
    return match.groupValues[1] + explicitParity
}

private fun Char.isAsciiWord() = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9'

private fun normalize(text: String): String = text.trim()
    .replace('：', ':').replace('［', '[').replace('］', ']')
    .replace('（', '(').replace('）', ')').replace('，', ',')
    .replace('－', '-').replace('–', '-').replace('—', '-').replace('～', '-').replace('~', '-')
