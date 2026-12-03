package com.example.campusschedule.importing

import com.example.campusschedule.data.CourseWeekRange
import com.example.campusschedule.data.DEFAULT_PERIOD_COUNT
import com.example.campusschedule.data.SemesterConfig
import com.example.campusschedule.data.WeekPattern
import com.google.gson.Gson

internal fun BrowserJsonTimetable.toImportDraft(): ImportedTimetable {
    if (rows.isEmpty()) throw BrowserJsonReadException("这个 JSON 文件没有课程安排。")
    if (rows.size > MAX_IMPORT_ROWS) throw BrowserJsonReadException("课程超过 $MAX_IMPORT_ROWS 条。")
    val gson = Gson()
    return ImportedTimetable(
        academicTerm = semester,
        school = school,
        periodCount = maxOf(DEFAULT_PERIOD_COUNT, rows.maxOf { it.course?.endPeriod ?: 0 }),
        rows = rows.map { row ->
            val source = row.course
            // An invalid schedule must be explicitly entered in the editor before the row can be included.
            val validPeriods = row.issues.none { it.field.startsWith("periods") ||
                it.field == "startPeriod" || it.field == "endPeriod" }
            val validWeeks = row.issues.none { it.field.startsWith("teachingWeeks") ||
                it.field.startsWith("weekRanges") || it.field == "weekType" }
            val warnings = source?.warnings.orEmpty()
            val notes = listOfNotNull(source?.rawWeekText, source?.rawText)
                .filter(String::isNotBlank).distinct().joinToString("\n\n")
            val course = draftCourse().let { blank ->
                if (source == null) blank
                else blank.copy(
                    name = source.courseName.orEmpty(),
                    teacher = source.teacher,
                    location = source.classroom?.takeIf(String::isNotBlank)
                        ?: source.building?.takeIf(String::isNotBlank),
                    building = source.building,
                    classroom = source.classroom,
                    day = source.weekday ?: blank.day,
                    startPeriod = if (validPeriods) source.startPeriod ?: 0 else 0,
                    endPeriod = if (validPeriods) source.endPeriod ?: 0 else 0,
                    weekRanges = if (validWeeks) source.weekRanges.map { range ->
                        CourseWeekRange(
                            requireNotNull(range.startWeek), requireNotNull(range.endWeek),
                            when (requireNotNull(range.weekType)) {
                                BrowserJsonWeekType.ALL -> WeekPattern.Every
                                BrowserJsonWeekType.ODD -> WeekPattern.Odd
                                BrowserJsonWeekType.EVEN -> WeekPattern.Even
                                BrowserJsonWeekType.UNKNOWN -> WeekPattern.Unknown
                            },
                        )
                    } else emptyList(),
                    sourceWarnings = gson.toJson(warnings),
                )
            }
            ImportRow(
                source = "JSON 第 " + (row.index + 1) + " 条",
                original = notes,
                course = course,
                missingDay = source?.weekday == null,
                issue = row.issues.joinToString("\n") { it.field + " · " + it.message }.ifBlank { null },
                included = row.canImport,
                warnings = warnings,
            )
        },
    )
}

internal fun recommendedJsonSemester(term: String?, semesters: List<SemesterConfig>): SemesterConfig? =
    term?.let { key -> semesters.singleOrNull { it.academicTerm == key } }?.takeIf { it.startDate != null }
