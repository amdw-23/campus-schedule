package com.example.campusschedule.data

import java.time.DayOfWeek

enum class CourseColor { Blue, Green, Violet, Amber, Pink }

enum class WeekPattern {
    Every, Odd, Even, Unknown;

    fun includes(week: Int): Boolean = when (this) {
        Every, Unknown -> true
        Odd -> week % 2 == 1
        Even -> week % 2 == 0
    }
}

data class CourseWeekRange(val startWeek: Int, val endWeek: Int, val pattern: WeekPattern = WeekPattern.Every) {
    fun includes(week: Int) = week in startWeek..endWeek && pattern.includes(week)

    val label: String get() {
        val range = if (startWeek == endWeek) "$startWeek" else "$startWeek–$endWeek"
        return when (pattern) {
            WeekPattern.Every -> range
            WeekPattern.Odd -> "$range（单）"
            WeekPattern.Even -> "$range（双）"
            WeekPattern.Unknown -> "$range（单双周未标注）"
        }
    }
}

data class ScheduledCourse(
    val id: Long = 0,
    val semesterId: String,
    val name: String,
    val teacher: String?,
    val location: String?,
    val day: DayOfWeek,
    val startPeriod: Int,
    val endPeriod: Int,
    val weekRanges: List<CourseWeekRange>,
    val color: CourseColor,
    val building: String? = null,
    val classroom: String? = null,
    val sourceWarnings: String? = null,
) {
    val periodLabel: String
        get() = if (startPeriod == endPeriod) "第${startPeriod}节" else "第${startPeriod}–${endPeriod}节"

    val weeksLabel: String get() = weekRanges.joinToString("、") { it.label }

    val displayLocation: String? get() =
        location?.takeIf(String::isNotBlank) ?: classroom?.takeIf(String::isNotBlank)
        ?: building?.takeIf(String::isNotBlank)

    fun occursIn(week: Int): Boolean = weekRanges.any { it.includes(week) }

    fun conflictsWith(other: ScheduledCourse): Boolean {
        if (semesterId != other.semesterId || day != other.day) return false
        if (startPeriod > other.endPeriod || other.startPeriod > endPeriod) return false
        return (1..MAX_TEACHING_WEEKS).any { occursIn(it) && other.occursIn(it) }
    }

    internal fun normalized() = copy(
        name = name.trim(),
        teacher = teacher?.trim()?.ifEmpty { null },
        location = location?.trim()?.ifEmpty { null },
        building = building?.trim()?.ifEmpty { null },
        classroom = classroom?.trim()?.ifEmpty { null },
    )

    internal fun validationError(semester: SemesterConfig): String? = when {
        name.isBlank() -> "请填写课程名称。"
        startPeriod !in 1..semester.periodCount || endPeriod !in startPeriod..semester.periodCount ->
            "节次须在 1–${semester.periodCount} 之间，开始节次不能晚于结束节次。"
        weekRanges.isEmpty() || weekRanges.any {
            it.startWeek !in 1..semester.weekCount || it.endWeek !in it.startWeek..semester.weekCount
        } -> "请填写有效的上课周段（1–${semester.weekCount} 周）。"
        weekRanges.any { range -> (range.startWeek..range.endWeek).none(range.pattern::includes) } ->
            "有周段没有符合所选单双周的上课周。"
        else -> null
    }

    internal fun isDuplicateOf(other: ScheduledCourse): Boolean =
        semesterId == other.semesterId && day == other.day && name == other.name &&
            teacher == other.teacher && displayLocation == other.displayLocation &&
            sameLocationField(building, other.building) &&
            sameLocationField(classroom, other.classroom) &&
            startPeriod == other.startPeriod && endPeriod == other.endPeriod &&
            (1..MAX_TEACHING_WEEKS).all { occursIn(it) == other.occursIn(it) }

    // Older and manually entered courses may only have a free-form location.
    private fun sameLocationField(left: String?, right: String?): Boolean {
        val first = left?.trim().orEmpty()
        val second = right?.trim().orEmpty()
        return first.isEmpty() || second.isEmpty() || first == second
    }
}
