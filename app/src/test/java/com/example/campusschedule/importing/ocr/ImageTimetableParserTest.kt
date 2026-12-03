package com.example.campusschedule.importing.ocr

import com.example.campusschedule.data.WeekPattern
import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageTimetableParserTest {
    private fun text(value: String, x: Int, y: Int, confidence: Float? = null, width: Int = 72): OcrLine =
        OcrLine(value, OcrBounds(x - width / 2, y - 8, x + width / 2, y + 8), confidence = confidence)

    private val headings = "一二三四五六日".mapIndexed { i, char -> text("星期$char", 160 + 120 * i, 48) }
    private val periods = (1..12).map { text("$it", 42, 118 + 60 * (it - 1), width = 15) }

    @Test
    fun findsColumnsAndRowsFromPositionsRegardlessOfInputOrder() {
        val cells = listOf(
            text("水文模型", 400, 103), text("教师：张明", 400, 120),
            text("地点：A101", 400, 137), text("周次：1-8（单周）[1-2节]", 400, 154),
            text("生态学", 760, 223), text("教师：李华", 760, 240),
            text("地点：B202", 760, 257), text("周次：2-10（双周）[3-4节]", 760, 274),
        )
        val page = OcrPage(985, 840, (headings + periods + cells).shuffled(kotlin.random.Random(123)))
        val rows = parseImageTimetable(page).timetable.rows
        assertEquals(2, rows.size)
        assertEquals(DayOfWeek.WEDNESDAY, rows[0].course.day)
        assertEquals(1..2, rows[0].course.startPeriod..rows[0].course.endPeriod)
        assertEquals("张明", rows[0].course.teacher)
        assertEquals("A101", rows[0].course.location)
        assertEquals(WeekPattern.Odd, rows[0].course.weekRanges.single().pattern)
        assertEquals(DayOfWeek.SATURDAY, rows[1].course.day)
        assertEquals(3..4, rows[1].course.startPeriod..rows[1].course.endPeriod)
        assertEquals(WeekPattern.Even, rows[1].course.weekRanges.single().pattern)
        assertTrue(rows.all { it.issue == null })
    }

    @Test
    fun splitsTwoCoursesInsideAColoredMergedCellAndJoinsWrappedTitle() {
        val raster = RasterColor { x, y -> if (x in 105..216 && y in 92..262) 0xD9E7FF else 0xFFFFFF }
        val cells = listOf(
            text("课程：水资源利用", 160, 102), text("与管理实践", 160, 119),
            text("教师：陈明", 160, 136), text("地点：A103", 160, 153), text("周次：1-4", 160, 170),
            text("课程：工程伦理", 160, 189), text("教师：李华", 160, 206),
            text("地点：B202", 160, 223), text("周次：5-8", 160, 240),
        )
        val rows = parseImageTimetable(OcrPage(985, 840, headings + periods + cells, raster)).timetable.rows
        assertEquals(2, rows.size)
        assertEquals("水资源利用与管理实践", rows.first().course.name)
        assertEquals("工程伦理", rows.last().course.name)
        assertTrue(rows.all { it.course.startPeriod == 1 && it.course.endPeriod == 3 })
        assertTrue(rows.all { it.issue == null })
        assertFalse(rows.first().course.occursIn(5))
    }

    @Test
    fun usesVisibleHorizontalRulesForAnUncoloredMergedCell() {
        val lines = listOf(text("高等数学", 160, 110), text("教师：张明", 160, 132),
            text("地点：A101", 160, 154), text("周次：3-4,6-8", 160, 178))
        val raster = RasterColor { x, y ->
            if (x in 102..217 && (y in 86..90 || y in 206..210)) 0x808080 else 0xFFFFFF
        }
        val item = parseImageTimetable(OcrPage(985, 840, headings + periods + lines, raster)).timetable.rows.single()
        assertEquals(1..2, item.course.startPeriod..item.course.endPeriod)
        assertFalse(item.course.occursIn(5))
        assertNull(item.issue)
    }

    @Test
    fun flagsMissingFieldsAndDoesNotInventWeekdaysInAnUnstructuredImage() {
        val text = text("设计实践", 880, 700, confidence = 0.34f)
        val result = parseImageTimetable(OcrPage(985, 840, headings + periods + text))
        val issue = result.timetable.rows.single().issue!!
        assertTrue("缺少周数" in issue)
        assertTrue("未识别地点" in issue)
        assertTrue("置信度低" in issue)
        val invalid = parseImageTimetable(OcrPage(800, 800, listOf(text)))
        assertEquals(0, invalid.timetable.rows.size)
        assertNotNull(invalid.message)
    }
}
