package com.example.campusschedule.importing.ocr

import com.example.campusschedule.data.WeekPattern
import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlin.math.abs
import org.junit.Test

class HohaiImageParserTest {
    @Test
    fun findsUnequalBandsAndExcludesFooterInCroppedAndOffsetImages() {
        for ((offsetX, offsetY) in listOf(0 to 0, 137 to 90)) {
            val dayEdges = (0..7).map { offsetX + 65 + it * 104 }
            val rowEdges = listOf(20, 75, 203, 263, 318, 361).map { it + offsetY }
            val raster = RasterColor { x, y ->
                val inside = x in offsetX + 4..dayEdges.last()
                val gray = when {
                    inside && (y in rowEdges || y == rowEdges.last() + 16) -> 190
                    y in rowEdges.first()..rowEdges.last() && (x in dayEdges || x == offsetX + 4) -> 190
                    inside && (y in offsetY + 2 until rowEdges.first()) -> 220
                    x in offsetX + 4 until dayEdges.first() && y in rowEdges.first()..rowEdges.last() -> 220
                    else -> 255
                }
                0xff000000.toInt() or gray or (gray shl 8) or (gray shl 16)
            }
            val grid = checkNotNull(locateHohaiGrid(820 + offsetX, 397 + offsetY, raster))
            assertTrue(grid.columns.zip(dayEdges).all { (actual, expected) -> abs(actual - expected) <= 2 })
            assertTrue(grid.rows.zip(rowEdges).all { (actual, expected) -> abs(actual - expected) <= 2 })
        }
        assertNull(locateHohaiGrid(820, 397, RasterColor { _, _ -> -1 }))
    }

    @Test
    fun parsesWrappedTitlesAndSeparateCoursesInOneCell() {
        val lines = listOf(
            "水环境评价与保护（双语课", "程）", "张老师,李老师", "3-4,6-8（双周）［3-4节］", "北教103",
            "----------", "土力学", "任君", "7(周)[3-4-5节]", "二号楼311",
        ).mapIndexed { i, text -> line(text, i) }
        val courses = parseHohaiCell(lines, day = 2, section = 1).map { it.row.course }

        assertEquals(2, courses.size)
        assertEquals("水环境评价与保护(双语课程)", courses[0].name)
        assertEquals("张老师,李老师", courses[0].teacher)
        assertEquals(DayOfWeek.WEDNESDAY, courses[0].day)
        assertEquals(listOf(3..4, 6..8), courses[0].weekRanges.map { it.startWeek..it.endWeek })
        assertEquals(setOf(WeekPattern.Even), courses[0].weekRanges.map { it.pattern }.toSet())
        assertEquals(5, courses[1].endPeriod)
        assertEquals("二号楼311", courses[1].location)
    }

    @Test
    fun deduplicatesExplicitSpansWithoutMergingSeparateSchedules() {
        fun candidate(section: Int, time: String = "7-8,15-16(周)[6-7-8-9-10节]"): HohaiCourseCandidate {
            val lines = listOf("水力学实验", "张淑君", time, "乐学楼实验室")
            return parseHohaiCell(lines.mapIndexed { i, text -> line(text, i) }, day = 1, section = section).single()
        }
        val rows = resolveHohaiCourseGroups(listOf(candidate(2), candidate(3), candidate(4), candidate(3, "13(周)[8-9节]")))
        assertEquals(2, rows.size)
        assertEquals(6, rows.first().course.startPeriod)
        assertEquals(10, rows.first().course.endPeriod)
    }

    @Test
    fun keepsUncertainCourseReviewableAndIgnoresIsolatedRoom() {
        val lines = listOf("材料实验", "徐伟", "北教303").mapIndexed { i, text -> line(text, i) }
        val row = parseHohaiCell(lines, day = 0, section = 4).single()
        assertNotNull(row.row.issue)
        assertEquals(emptyList<Any>(), row.row.course.weekRanges)
        assertEquals(10, row.row.course.startPeriod)
        assertEquals(emptyList<HohaiCourseCandidate>(), parseHohaiCell(listOf(lines.last()), 0, 4))
    }

    @Test
    fun recoversFaintMarkersWithoutInventingMissingWeekSeparators() {
        val time = checkNotNull(readHohaiScheduleMarker("1-4.6(周)3-4节"))
        assertEquals("1-4,6(周)", time.rawWeeks)
        assertEquals(3..4, time.slots)
        assertTrue(time.estimated)
        val faint = checkNotNull(readHohaiScheduleMarker("7-8.15-16(間)[6-7-8-9-10节"))
        assertEquals(6..10, faint.slots)
        assertTrue(faint.estimated)
        assertEquals("47-9(周)", readHohaiScheduleMarker("47-9(周)[1-2节]")?.rawWeeks)
        assertNull(readHohaiScheduleMarker("北教203"))
        for (ambiguous in listOf("46(周)[1-2节]", "24,6,8(周)[1-2节]")) {
            val lines = listOf("实验课", "任君", ambiguous, "北教103").mapIndexed { i, text -> line(text, i) }
            val row = parseHohaiCell(lines, 0, 0).single().row
            assertTrue(row.course.weekRanges.isEmpty())
            assertTrue(row.original.contains(ambiguous))
            assertNotNull(row.issue)
        }
    }

    private fun line(text: String, index: Int) = OcrLine(text, OcrBounds(10, index * 20, 200, index * 20 + 16))
}
