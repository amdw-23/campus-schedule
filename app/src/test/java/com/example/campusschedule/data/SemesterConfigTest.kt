package com.example.campusschedule.data

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SemesterConfigTest {
    @Test
    fun teachingWeeksCrossCalendarYearAndUnconfiguredWeeksAreUnavailable() {
        val semester = SemesterConfig("term", "跨年学期", LocalDate.of(2026, 12, 21), 3)
        assertNull(SemesterConfig.Default.weekFor(LocalDate.of(2027, 1, 1)))
        assertEquals(2, semester.weekFor(LocalDate.of(2027, 1, 1)))
        assertEquals(3, semester.weekFor(LocalDate.of(2027, 1, 4)))
        assertNull(semester.weekFor(LocalDate.of(2027, 1, 11)))
    }

    @Test
    fun configuredSemesterUsesStartWeekMondayAndHasAnEnd() {
        val semester = SemesterConfig(
            id = "term",
            name = "春季学期",
            startDate = LocalDate.of(2026, 3, 4),
            weekCount = 2,
        )
        assertNull(semester.weekFor(LocalDate.of(2026, 3, 1)))
        assertEquals(1, semester.weekFor(LocalDate.of(2026, 3, 2)))
        assertEquals(1, semester.weekFor(LocalDate.of(2026, 3, 8)))
        assertEquals(2, semester.weekFor(LocalDate.of(2026, 3, 15)))
        assertNull(semester.weekFor(LocalDate.of(2026, 3, 16)))
    }

    @Test
    fun lastSupportedWeekSpansNewYearAndIncludesSunday() {
        val start = LocalDate.of(2024, 1, 1)
        val semester = SemesterConfig("long", "跨年学期", start, MAX_TEACHING_WEEKS)
        assertNull(semester.weekFor(start.minusDays(1)))
        assertEquals(9, semester.weekFor(LocalDate.of(2024, 2, 29)))
        assertEquals(53, semester.weekFor(LocalDate.of(2025, 1, 5)))
        assertNull(semester.weekFor(LocalDate.of(2025, 1, 6)))
    }
}
