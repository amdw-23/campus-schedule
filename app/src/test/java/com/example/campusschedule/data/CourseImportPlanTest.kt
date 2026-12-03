package com.example.campusschedule.data

import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseImportPlanTest {
    private val semester = SemesterConfig("term", "测试", LocalDate.of(2026, 9, 7), 20)
    private val course = ScheduledCourse(
        semesterId = semester.id, name = "数学", teacher = null, location = "A101",
        day = DayOfWeek.MONDAY, startPeriod = 10, endPeriod = 12,
        weekRanges = listOf(CourseWeekRange(1, 5, WeekPattern.Odd)), color = CourseColor.Blue,
    )

    @Test
    fun appendSkipsEquivalentWeeksAndChecksRetainedCourses() {
        val duplicate = course.copy(weekRanges = listOf(1, 3, 5).map { CourseWeekRange(it, it) })
        val conflict = course.copy(name = "冲突课程", weekRanges = listOf(CourseWeekRange(5, 6)))
        val free = course.copy(name = "隔周课程", weekRanges = listOf(CourseWeekRange(1, 5, WeekPattern.Even)))
        val report = plan(ImportMode.Append, listOf(duplicate, conflict, free), listOf(course.copy(id = 9)))
        assertEquals(listOf(0), report.duplicates.map { it.index })
        assertEquals(listOf(1), report.errors.map { it.index })
        assertEquals(listOf(2), report.accepted.map { it.index })
        assertFalse(report.canCommit)
    }

    @Test
    fun replaceChecksOnlyNewRowsAndAnEmptyReplacementCannotCommit() {
        val stored = course.copy(id = 9)
        val single = plan(ImportMode.Replace, listOf(course), listOf(stored))
        assertEquals(1, single.existingCount)
        assertTrue(single.canCommit)
        val both = plan(ImportMode.Replace, listOf(course, course.copy(name = "冲突")), listOf(stored))
        assertFalse(both.canCommit)
        assertFalse(plan(ImportMode.Replace, emptyList(), listOf(stored)).canCommit)
    }

    @Test
    fun sameRoomNumberInDifferentBuildingsIsAConflictRatherThanADuplicate() {
        val north = course.copy(building = "北教", classroom = "101")
        val south = north.copy(building = "南教")
        val report = plan(ImportMode.Append, listOf(south), listOf(north.copy(id = 9)))
        assertTrue(report.duplicates.isEmpty())
        assertEquals(listOf(0), report.errors.map { it.index })
        assertFalse(report.canCommit)
        val batch = plan(ImportMode.Append, listOf(north, south), emptyList())
        assertEquals(listOf(0), batch.accepted.map { it.index })
        assertEquals(listOf(1), batch.errors.map { it.index })
    }

    @Test
    fun oldFreeFormLocationsAndWhitespaceStillAllowDuplicateDetection() {
        val incoming = course.copy(building = " 北教 ", classroom = " 101 ")
        val legacy = course.copy(id = 9, name = " 数学 ", location = " A101 ")
        val report = plan(ImportMode.Append, listOf(incoming), listOf(legacy))
        assertEquals(listOf(0), report.duplicates.map { it.index })
        assertTrue(report.errors.isEmpty())

        val conflicting = legacy.copy(id = 10, building = "南教", classroom = "101")
        val mixed = plan(ImportMode.Append, listOf(incoming), listOf(legacy, conflicting))
        assertTrue(mixed.duplicates.isEmpty())
        assertEquals(listOf(0), mixed.errors.map { it.index })
    }

    private fun plan(mode: ImportMode, incoming: List<ScheduledCourse>, existing: List<ScheduledCourse>) =
        planCourseImport(
            ImportTarget(semester, create = false), mode,
            incoming.mapIndexed(::ImportCandidate), existing, null, null, semester,
        )
}
