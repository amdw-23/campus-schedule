package com.example.campusschedule.importing

import com.example.campusschedule.data.SemesterConfig
import com.example.campusschedule.data.WeekPattern
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserJsonImportDraftTest {
    @Test
    fun keepsSourceMetadataAndTheExactUnknownWeeks() {
        val draft = read(VALID).rows.single()
        val course = draft.course
        assertTrue(draft.included)
        assertNull(draft.issue)
        assertEquals(listOf(3, 4, 6, 7, 8), (1..10).filter(course::occursIn))
        assertTrue(course.weekRanges.all { it.pattern == WeekPattern.Unknown })
        assertEquals("【北教】", course.building)
        assertEquals("北教北教303", course.classroom)
        assertEquals(course.classroom, course.location)
        assertEquals("""["NO_EXPLICIT_WEEK_PARITY"]""", course.sourceWarnings)
        assertEquals(listOf("NO_EXPLICIT_WEEK_PARITY"), draft.warnings)
        assertTrue(draft.original.contains("3-4,6-8(周)"))
    }

    @Test
    fun leavesInvalidTimingFieldsBlankForExplicitCorrection() {
        val invalid = VALID.replace("[1,2]", "[1,3]").replace(""""endPeriod":2""", """"endPeriod":3""")
            .replace("[3,4,6,7,8]", "[3,4,5,6,7,8]")
        val drafts = read("$invalid,$VALID").rows
        assertFalse(drafts[0].included)
        assertEquals(0, drafts[0].course.startPeriod)
        assertEquals(0, drafts[0].course.endPeriod)
        assertTrue(drafts[0].course.weekRanges.isEmpty())
        assertTrue(requireNotNull(drafts[0].issue).contains("不连续"))
        assertTrue(drafts[1].included)
    }

    @Test
    fun recommendsOnlyAUniqueConfiguredMatch() {
        val term = SemesterConfig("a", "目标学期", LocalDate.of(2026, 9, 7), 18, academicTerm = "2026-2027-1")
        val other = term.copy(id = "b", academicTerm = "2026-2027-2")
        assertEquals(term, recommendedJsonSemester(term.academicTerm, listOf(other, term)))
        assertNull(recommendedJsonSemester(term.academicTerm, listOf(term, term.copy(id = "c", startDate = null))))
        assertNull(recommendedJsonSemester(term.academicTerm, listOf(term.copy(startDate = null))))
        assertNull(recommendedJsonSemester(term.academicTerm, listOf(other)))
        assertNull(recommendedJsonSemester(null, listOf(term)))
    }

    private fun read(rows: String) =
        BrowserJsonTimetableReader.read("""{"schemaVersion":1,"courses":[$rows]}""".byteInputStream()).toImportDraft()

    private companion object {
        val VALID = """{
            "courseName":"模拟课","teacher":"模拟教师","building":"【北教】","classroom":"北教北教303",
            "weekday":2,"startPeriod":1,"endPeriod":2,"periods":[1,2],"teachingWeeks":[3,4,6,7,8],
            "weekType":"UNKNOWN","weekRanges":[
                {"startWeek":3,"endWeek":4,"weekType":"UNKNOWN"},
                {"startWeek":6,"endWeek":8,"weekType":"UNKNOWN"}
            ],
            "rawWeekText":"3-4,6-8(周)[1-2节]","warnings":["NO_EXPLICIT_WEEK_PARITY"]
        }"""
    }
}
