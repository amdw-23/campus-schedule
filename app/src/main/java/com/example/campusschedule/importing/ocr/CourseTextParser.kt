package com.example.campusschedule.importing.ocr

import com.example.campusschedule.data.MAX_PERIOD_COUNT
import com.example.campusschedule.importing.ImportRow
import com.example.campusschedule.importing.draftCourse
import com.example.campusschedule.importing.parseWeekRanges
import java.text.Normalizer
import java.time.DayOfWeek

private val periods = Regex("""(?:\[|\()?(\d{1,2}(?:-\d{1,2})*)节(?:]|\))?$""")
private val bracketedPeriods = Regex("""\[(\d{1,2}(?:-\d{1,2})*)]$""")
private val uncertainWeek = Regex("""^(\d{1,2}(?:[-,]\d{1,2})*)\((?:[^\d(),\[\]-]{0,2})\)?(?=[\[({|]|\d)(.+)$""")
private val adjacentFields = Regex("""^(\d{1,2}(?:[-,]\d{1,2})*)([^\d,\-\[\]]{0,3})(\[[^\[]+)$""")
private val periodText = Regex("""^[\[({|]?((?:\d{1,2}|[Zz])(?:-(?:\d{1,2}|[Zz]))*)[^\d,-]{0,2}[\])}]?$""")
private val weeksOnly = Regex("""^\d{1,2}(?:[-,]\d{1,2})*.*周.*$""")
private val separator = Regex("""^[\s\-=_·.‑]+$""")
private val teacherLabel = Regex("""^(?:任课教师|教师|老师)[: ]+""")
private val roomLabel = Regex("""^(?:上课地点|地点|教室)[: ]+""")
private val roomLike = Regex("""北教|南教|教学楼|实验室|机房|体育场|体育馆|[0-9]{3}|[0-9]+号楼""")
private val teacherLike = Regex("""[\p{IsHan}·]{2,5}(?:[,、/][\p{IsHan}·]{2,5})*""")

internal fun normalizeHohaiText(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC).trim()
        .replace('–', '-').replace('—', '-').replace('−', '-')
        .replace('、', ',').replace('【', '[').replace('】', ']')

internal data class HohaiScheduleMarker(val rawWeeks: String, val slots: IntRange?, val estimated: Boolean = false)

internal fun readHohaiScheduleMarker(text: String): HohaiScheduleMarker? {
    val original = normalizeHohaiText(text).filterNot(Char::isWhitespace)
    val compact = original.replace(Regex("""(?<=\d)\.(?=\d)"""), ",")
        .replace("(®)", "(周)").replace("(◎)", "(周)")
    // A week suffix establishes where the timetable's period expression starts, even when brackets are faint.
    val explicitWeek = Regex("""^(\d{1,2}(?:[-,]\d{1,2})*(?:\((?:[单双]周?|周)\)|[单双]?周))(.+)$""").matchEntire(compact)
    if (explicitWeek != null) {
        val suffix = explicitWeek.groupValues[2]
        val exact = (periods.matchEntire(suffix) ?: bracketedPeriods.matchEntire(suffix))?.groupValues?.get(1)
        val fuzzy = periodText.matchEntire(suffix)?.groupValues?.get(1)?.replace('Z', '2')?.replace('z', '2')
        val digits = exact ?: fuzzy
        val slots = readSlots(digits) ?: if (exact == null && digits != null && '-' in digits && digits.endsWith('5')) {
            readSlots(digits.dropLast(1))
        } else null
        return HohaiScheduleMarker(explicitWeek.groupValues[1], slots, exact == null || compact != original)
    }
    val adjacent = adjacentFields.matchEntire(compact)
    if (adjacent != null) {
        val text = adjacent.groupValues[3]
        val digits = periodText.matchEntire(text)?.groupValues?.get(1)
            ?.replace('Z', '2')?.replace('z', '2')
        val slots = readSlots(digits) ?: if (digits != null && '-' in digits && digits.endsWith('5')) {
            readSlots(digits.dropLast(1))
        } else null
        if (slots != null) return HohaiScheduleMarker(adjacent.groupValues[1] + "(周)", slots, estimated = true)
    }
    val uncertain = uncertainWeek.matchEntire(compact)
    if (uncertain != null) {
        val slots = periodText.matchEntire(uncertain.groupValues[2])?.groupValues?.get(1)
            ?.replace('Z', '2')?.replace('z', '2')?.let(::readSlots)
        if (slots != null) return HohaiScheduleMarker(uncertain.groupValues[1] + "(周)", slots, estimated = true)
    }
    val match = periods.find(compact) ?: bracketedPeriods.find(compact)
    if (match == null) {
        return if (weeksOnly.matches(compact)) HohaiScheduleMarker(compact.substringBefore('['), null) else null
    }
    val prefix = compact.substring(0, match.range.first).trimEnd('[', '(', '|')
    if (prefix.isNotEmpty() && !prefix.first().isDigit()) return null
    return HohaiScheduleMarker(prefix, readSlots(match.groupValues[1]), compact != original)
}

private fun readSlots(text: String?): IntRange? {
    if (text == null) return null
    val values = text.split('-').map(String::toInt)
    val slots = if (values.size <= 2 || values.zipWithNext().all { (a, b) -> b == a + 1 }) {
        val start = values.first()
        val end = values.last()
        (start..end).takeIf { start in 1..MAX_PERIOD_COUNT && end in start..MAX_PERIOD_COUNT }
    } else null
    return slots
}

internal data class HohaiCourseCandidate(val section: Int, val row: ImportRow, val explicitPeriods: Boolean)

internal fun parseHohaiCell(lines: List<OcrLine>, day: Int, section: Int): List<HohaiCourseCandidate> {
    val blocks = mutableListOf<MutableList<OcrLine>>()
    var current = mutableListOf<OcrLine>()
    for (line in lines.filter { it.text.isNotBlank() }.sortedBy { it.bounds.y }) {
        val last = current.lastOrNull()
        val divider = separator.matches(normalizeHohaiText(line.text))
        if (divider || (last != null && line.bounds.top - last.bounds.bottom > maxOf(last.bounds.height, line.bounds.height) * 1.7f)) {
            if (current.isNotEmpty()) blocks.add(current)
            current = mutableListOf()
        }
        if (!divider) current.add(line)
    }
    if (current.isNotEmpty()) blocks.add(current)
    return blocks.flatMap { parseHohaiBlock(it, DayOfWeek.of(day + 1), section) }
}

private fun parseHohaiBlock(lines: List<OcrLine>, day: DayOfWeek, section: Int): List<HohaiCourseCandidate> {
    val markers = lines.map { readHohaiScheduleMarker(it.text) }
    val results = mutableListOf<HohaiCourseCandidate>()
    var from = 0
    var index = 0
    while (index < lines.size) {
        val marker = markers[index]
        if (marker == null) {
            index++
            continue
        }
        var through = index + 1
        val next = markers.getOrNull(through)
        val joined = if (marker.slots == null && next != null && next.rawWeeks.isEmpty() && next.slots != null) {
            through++
            marker.copy(slots = next.slots)
        } else marker
        val lastMarker = through - 1
        val room = lines.getOrNull(through)?.takeIf {
            markers[through] == null && (through == lines.lastIndex || roomLike.containsMatchIn(it.text) || roomLabel.containsMatchIn(it.text))
        }
        if (room != null) through++
        if (index > from) {
            results += buildCandidate(lines.subList(from, index), lines.subList(index, lastMarker + 1), room, joined, day, section)
        }
        from = through
        index = through
    }
    if (results.isEmpty() && lines.size >= 3 && roomLike.containsMatchIn(lines.last().text) &&
        teacherLike.matches(normalizeHohaiText(lines[lines.lastIndex - 1].text))
    ) {
        results += buildCandidate(lines.dropLast(1), emptyList(), lines.last(), HohaiScheduleMarker("", null), day, section)
    }
    return results
}

private fun buildCandidate(
    heading: List<OcrLine>,
    time: List<OcrLine>,
    room: OcrLine?,
    marker: HohaiScheduleMarker,
    day: DayOfWeek,
    section: Int,
): HohaiCourseCandidate {
    val titleLines = heading.map { normalizeHohaiText(it.text).trimStart('|', '[') }
    val teacher = titleLines.last().takeIf {
        titleLines.size >= 2 && (teacherLabel.containsMatchIn(it) || teacherLike.matches(it.replace(" ", "").replace('カ', '力')))
    }
    val title = (if (teacher == null) titleLines else titleLines.dropLast(1)).joinToString("")
    val weekText = marker.rawWeeks
    val weeks = if ('周' in weekText || '单' in weekText || '双' in weekText) {
        parseWeekRanges(weekText)?.takeIf { ranges ->
            // One semester of this template occupies at most half an academic year. Keep
            // unusual OCR values in the reference text for manual confirmation.
            ranges.all { it.endWeek <= 26 } &&
                ranges.zipWithNext().all { (previous, next) -> previous.endWeek < next.startWeek }
        }
    } else null
    val sourceLines = heading + time + listOfNotNull(room)
    val issues = listOfNotNull(
        "周次或节次标记不清，请核对".takeIf { marker.estimated },
        "节次与所在大节不一致，请核对".takeIf {
            marker.slots?.let { slots -> hohaiSectionPeriods[section].none { it in slots } } == true
        },
        "未确认周数".takeIf { weeks == null },
        "节次按大节暂填，请核对".takeIf { marker.slots == null },
        "未确认教师".takeIf { teacher == null },
        "未确认地点".takeIf { room == null },
        "部分文字置信度较低".takeIf { sourceLines.any { (it.confidence ?: 1f) < 0.55f } },
    )
    val slots = marker.slots ?: hohaiSectionPeriods[section]
    val course = draftCourse(day).copy(
        name = title, teacher = teacher?.replace(teacherLabel, ""),
        location = room?.text?.let(::normalizeHohaiText)?.replace(roomLabel, ""),
        startPeriod = slots.first, endPeriod = slots.last, weekRanges = weeks.orEmpty(),
    )
    val source = "图片 周" + "一二三四五六日"[day.value - 1] + " · 第" + (section + 1) + "大节"
    return HohaiCourseCandidate(
        section, ImportRow(source, sourceLines.joinToString("\n") { it.text }, course, issue = issues.joinToString("；").ifEmpty { null }),
        marker.slots != null,
    )
}

internal val hohaiSectionPeriods = listOf(1..2, 3..5, 6..7, 8..9, 10..12)
