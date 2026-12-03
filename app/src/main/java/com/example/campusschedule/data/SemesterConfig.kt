package com.example.campusschedule.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

const val DEFAULT_PERIOD_COUNT = 12
const val MAX_TEACHING_WEEKS = 53
const val MAX_PERIOD_COUNT = 24

data class SemesterConfig(
    val id: String,
    val name: String,
    val startDate: LocalDate?,
    val weekCount: Int,
    val periodCount: Int = DEFAULT_PERIOD_COUNT,
    val academicTerm: String? = null,
    val school: String? = null,
) {
    init {
        require(weekCount in 1..MAX_TEACHING_WEEKS)
        require(periodCount in DEFAULT_PERIOD_COUNT..MAX_PERIOD_COUNT)
    }

    fun weekFor(date: LocalDate): Int? {
        val firstMonday = startDate?.with(DayOfWeek.MONDAY) ?: return null
        val monday = date.with(DayOfWeek.MONDAY)
        val week = ChronoUnit.WEEKS.between(firstMonday, monday) + 1
        return if (week in 1L..weekCount.toLong()) week.toInt() else null
    }

    companion object {
        val Default = SemesterConfig("default", "旧课表", null, MAX_TEACHING_WEEKS)
    }
}
