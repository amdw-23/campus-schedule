package com.example.campusschedule.importing

import com.example.campusschedule.data.ScheduledCourse
import com.example.campusschedule.importing.ocr.OcrBounds
import com.example.campusschedule.importing.ocr.OcrLine
import com.example.campusschedule.importing.ocr.parseHohaiCell
import java.io.ByteArrayOutputStream
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Test

class ImportSourceContractTest {
    @Test
    fun xlsOcrAndBrowserAgreeOnTheSameSourceArrangement() {
        val source = listOf("综合实训", "顾老师", "2-8(双周)[5-8节]", "实验楼101")
        val ocr = parseHohaiCell(source.mapIndexed { i, text ->
            OcrLine(text, OcrBounds(0, i * 18, 320, i * 18 + 14))
        }, day = 3, section = 2).single().row.course

        val bytes = ByteArrayOutputStream()
        HSSFWorkbook().use { book ->
            val sheet = book.createSheet()
            sheet.createRow(0).createCell(0).setCellValue("河海大学个人课表")
            val headings = sheet.createRow(1)
            "一二三四五六日".forEachIndexed { index, day ->
                headings.createCell(index + 1).setCellValue("星期$day")
            }
            val row = sheet.createRow(2)
            row.createCell(0).setCellValue("第三大节")
            row.createCell(4).setCellValue(source.joinToString("\n"))
            book.write(bytes)
        }
        val excel = parseHohaiTimetable(ExcelWorkbookReader.read(bytes.toByteArray().inputStream())).rows.single().course
        val file = checkNotNull(javaClass.getResourceAsStream("/fixtures/hohai-synthetic.json"))
        val browser = file.use(BrowserJsonTimetableReader::read).toImportDraft().rows
            .single { it.course.classroom == "实验楼101" }.course

        val expected = listOf("综合实训", "顾老师", "实验楼101", 4, 5, 8, listOf(2, 4, 6, 8))
        for (course in listOf(excel, ocr, browser)) assertEquals(expected, sharedFields(course))
        assertEquals("【实验楼】", browser.building)
    }

    private fun sharedFields(course: ScheduledCourse): List<Any?> = listOf(
        course.name, course.teacher, course.displayLocation, course.day.value,
        course.startPeriod, course.endPeriod, (1..26).filter(course::occursIn),
    )
}
