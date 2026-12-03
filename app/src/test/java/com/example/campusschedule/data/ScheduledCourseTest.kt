package com.example.campusschedule.data

import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledCourseTest {
    private val course = ScheduledCourse(
        semesterId = "term",
        name = "数学",
        teacher = null,
        location = null,
        day = DayOfWeek.MONDAY,
        startPeriod = 2,
        endPeriod = 4,
        weekRanges = listOf(CourseWeekRange(3, 5, WeekPattern.Odd)),
        color = CourseColor.Blue,
    )

    @Test
    fun includesOnlyMatchingWeeksWithinInclusiveRange() {
        assertFalse(course.occursIn(1))
        assertTrue(course.occursIn(3))
        assertFalse(course.occursIn(4))
        assertTrue(course.occursIn(5))
        assertFalse(course.occursIn(7))
    }

    @Test
    fun sharedEndpointInBothRangesConflicts() {
        val other = course.copy(startPeriod = 4, endPeriod = 6, weekRanges = listOf(CourseWeekRange(5, 6, WeekPattern.Odd)))
        assertTrue(course.conflictsWith(other))
        assertTrue(other.conflictsWith(course))
    }

    @Test
    fun oddAndEvenCoursesCanShareTheSamePeriods() {
        assertFalse(course.conflictsWith(course.copy(weekRanges = listOf(CourseWeekRange(3, 5, WeekPattern.Even)))))
        assertTrue(course.conflictsWith(course.copy(weekRanges = listOf(CourseWeekRange(3, 5)))))
    }

    @Test
    fun overlappingWeekRangeWithoutMatchingParityDoesNotConflict() {
        val other = course.copy(weekRanges = listOf(CourseWeekRange(4, 4)))
        assertFalse(course.conflictsWith(other))
    }

    @Test
    fun differentTimesDaysWeeksAndSemestersDoNotConflict() {
        assertFalse(course.conflictsWith(course.copy(startPeriod = 5, endPeriod = 6)))
        assertFalse(course.conflictsWith(course.copy(day = DayOfWeek.TUESDAY)))
        assertFalse(course.conflictsWith(course.copy(weekRanges = listOf(CourseWeekRange(6, 7)))))
        assertFalse(course.conflictsWith(course.copy(semesterId = "other-term")))
    }
    @Test
    fun multipleRangesKeepGapAndParity() {
        val split = course.copy(weekRanges = listOf(CourseWeekRange(3, 4), CourseWeekRange(6, 8, WeekPattern.Even)))
        assertFalse(split.occursIn(5))
        assertFalse(split.occursIn(7))
        assertTrue(split.occursIn(8))
        assertFalse(split.conflictsWith(course.copy(weekRanges = listOf(CourseWeekRange(5, 5)))))
    }

    @Test
    fun unknownWeekPatternIncludesOnlyWeeksExplicitlyListedInItsRanges() {
        val split = course.copy(weekRanges = listOf(
            CourseWeekRange(3, 4, WeekPattern.Unknown),
            CourseWeekRange(6, 8, WeekPattern.Unknown),
        ))
        assertEquals(listOf(3, 4, 6, 7, 8), (1..10).filter(split::occursIn))
        assertTrue(split.weeksLabel.contains("单双周未标注"))
        assertFalse(split.conflictsWith(course.copy(weekRanges = listOf(CourseWeekRange(5, 5)))))
    }

    @Test
    fun unknownWeekPatternConflictsWithEitherParityWhenAWeekActuallyOverlaps() {
        val unknown = course.copy(weekRanges = listOf(CourseWeekRange(3, 4, WeekPattern.Unknown)))
        val odd = course.copy(weekRanges = listOf(CourseWeekRange(3, 4, WeekPattern.Odd)))
        val even = course.copy(weekRanges = listOf(CourseWeekRange(3, 4, WeekPattern.Even)))
        assertTrue(unknown.conflictsWith(odd))
        assertTrue(even.conflictsWith(unknown))
        assertFalse(odd.conflictsWith(even))
    }
}
