package com.example.campusschedule.data

import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SchedulePropertyTest {
    private val semester = SemesterConfig("generated", "随机课表", LocalDate.of(2026, 12, 28), 53, 24)

    @Test
    fun generatedConflictsAgreeWithExpandedDayPeriodAndWeekCells() {
        val generator = Random(318516717)
        repeat(4000) {
            val first = generate(generator)
            val second = generate(generator)
            val expected = first.semesterId == second.semesterId && cells(first).any(cells(second)::contains)
            assertEquals(expected, first.conflictsWith(second))
            assertEquals(expected, second.conflictsWith(first))
        }
    }

    @Test
    fun generatedReviewsSeparateEquivalentWeeksFromOtherBuildings() {
        val generator = Random(1529)
        repeat(250) {
            val first = generate(generator).copy(semesterId = semester.id, building = "北楼", classroom = "101")
            val ranges = (1..53).filter(first::occursIn).map { CourseWeekRange(it, it) }
            val equivalent = first.copy(weekRanges = ranges, color = CourseColor.Pink)
            val otherBuilding = equivalent.copy(building = "南楼")
            val review = planCourseImport(ImportTarget(semester, false), ImportMode.Append,
                listOf(ImportCandidate(0, equivalent), ImportCandidate(1, otherBuilding)), listOf(first),
                null, null, semester)
            assertEquals(listOf(0), review.duplicates.map { it.index })
            assertEquals(listOf(1), review.errors.map { it.index })
            assertFalse(review.canCommit)
        }
    }

    @Test
    fun arbitrarySemesterLengthsAgreeWithDayOffsetsAcrossYears() {
        val generator = Random(2556)
        repeat(1000) {
            val length = generator.nextInt(1, 54)
            val offset = generator.nextInt(-8, 380)
            val config = semester.copy(weekCount = length)
            val week = if (offset in 0 until length * 7) offset / 7 + 1 else null
            assertEquals(week, config.weekFor(checkNotNull(config.startDate).plusDays(offset.toLong())))
        }
    }

    @Test
    fun onlyAnExplicitEmptyBackupCanReplaceWithZeroCourses() {
        val target = ImportTarget(semester, create = false, restoreSettings = true)
        fun review(target: ImportTarget) = planCourseImport(target, ImportMode.Replace, emptyList(),
            listOf(generate(Random(42))), null, null, semester)
        assertFalse(review(target).canCommit)
        assertTrue(review(target.copy(allowEmptyBackup = true)).canCommit)
    }

    private fun generate(random: Random): ScheduledCourse {
        val firstPeriod = random.nextInt(1, 23)
        val weeks = List(random.nextInt(1, 5)) {
            val start = random.nextInt(1, 51)
            CourseWeekRange(start, random.nextInt(start + 1, 54), WeekPattern.entries.random(random))
        }
        return ScheduledCourse(semesterId = if (random.nextBoolean()) semester.id else "other",
            name = "模拟课", teacher = "老师", location = "101",
            day = DayOfWeek.of(random.nextInt(1, 8)), startPeriod = firstPeriod,
            endPeriod = random.nextInt(firstPeriod, 25), weekRanges = weeks, color = CourseColor.Blue)
    }

    private fun cells(course: ScheduledCourse): Set<Triple<Int, Int, Int>> = buildSet {
        for (range in course.weekRanges) for (week in range.startWeek..range.endWeek) {
            if (range.pattern == WeekPattern.Odd && week % 2 == 0) continue
            if (range.pattern == WeekPattern.Even && week % 2 == 1) continue
            for (period in course.startPeriod..course.endPeriod) add(Triple(course.day.value, period, week))
        }
    }
}
