package com.example.campusschedule.importing

import com.example.campusschedule.data.WeekPattern
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExcelImportTest {
    @Test
    fun readsBinaryWorkbookAndSeparatesCourseBlocksFromNotes() {
        val bytes = ByteArrayOutputStream()
        HSSFWorkbook().use { workbook ->
            val sheet = workbook.createSheet("Sheet1")
            sheet.createRow(0).createCell(0).setCellValue("河海大学 学生个人课表")
            sheet.createRow(1).createCell(0).setCellValue("学年学期：2026-2027-1 打印日期：2026-10-17")
            sheet.createRow(2).createCell(0).setCellValue("第五大节(10-12小节 18:30-20:55)")
            val header = sheet.createRow(3)
            "一二三四五六日".forEachIndexed { index, day ->
                header.createCell(index + 1).setCellValue("星期$day")
            }
            val first = sheet.createRow(4)
            first.createCell(0).setCellValue("第一大节")
            first.createCell(1).setCellValue(
                "\n甲课\n张老师,赵老师\n3-4,6-8([周])[1-2节]\n教室\n\n乙课\n\n10([双周])[1-2节]\n",
            )
            sheet.createRow(5).createCell(1).setCellValue("备注：课程设计 16周")
            workbook.write(bytes)
        }
        val parsed = parseHohaiTimetable(ExcelWorkbookReader.read(bytes.toByteArray().inputStream()))
        assertEquals("2026-2027-1", parsed.academicTerm)
        assertEquals(12, parsed.periodCount)
        assertEquals(3, parsed.rows.size)
        assertEquals("张老师,赵老师", parsed.rows.first().course.teacher)
        assertFalse(parsed.rows.first().course.occursIn(5))
        assertNull(parsed.rows[1].course.location)
        assertEquals(WeekPattern.Even, parsed.rows[1].course.weekRanges.single().pattern)
        assertTrue(parsed.rows.last().missingDay)
        assertFalse(parsed.rows.last().included)
        assertNotNull(parsed.rows.last().issue)
    }

    @Test
    fun parsesGlobalAndPerRangeParityAndRejectsImpossibleSelections() {
        val shared = parseWeekRanges("3-4，6-8（［双周］）")!!
        assertEquals(listOf(WeekPattern.Even, WeekPattern.Even), shared.map { it.pattern })
        val mixed = parseWeekRanges("3-5(单),6-8(双)")!!
        assertEquals(listOf(WeekPattern.Odd, WeekPattern.Even), mixed.map { it.pattern })
        assertEquals(4, parseWeekRanges("3,4([双周])")?.single()?.startWeek)
        assertNull(parseWeekRanges("3([双周])"))
        assertNull(parseWeekRanges("8-3([周])"))
        assertNull(parseWeekRanges("1-8(节假日除外)"))
    }
    @Test
    fun readsXlsxInlineAndSharedTextThroughWorkbookRelationships() {
        val bytes = ByteArrayOutputStream()
        val header = "一二三四五六日".mapIndexed { index, day ->
            """<c r="${'B' + index}2" t="inlineStr"><is><t>星期$day</t></is></c>"""
        }.joinToString("")
        val files = mapOf(
            "xl/workbook.xml" to """
                <workbook xmlns:r="urn:relationships">
                  <sheets><sheet name="课程表" r:id="sheet-ref"/></sheets>
                </workbook>
            """.trimIndent(),
            "xl/_rels/workbook.xml.rels" to """
                <Relationships>
                  <Relationship Id="sheet-ref" Type="office/worksheet" Target="worksheets/actual.xml"/>
                  <Relationship Id="texts" Type="office/sharedStrings" Target="sharedStrings.xml"/>
                </Relationships>
            """.trimIndent(),
            "xl/sharedStrings.xml" to """
                <sst><si><r><t>河海大学</t></r><r><t>学生个人课表</t></r></si>
                <si><t>甲课&#10;教师&#10;1-8([单周])[10-12节]&#10;教室</t></si></sst>
            """.trimIndent(),
            "xl/worksheets/actual.xml" to """
                <worksheet><sheetData>
                  <row r="1"><c r="A1" t="s"><v>0</v></c></row>
                  <row r="2">$header</row>
                  <row r="3"><c r="A3" t="inlineStr"><is><t>第五大节</t></is></c>
                    <c r="H3" t="s"><v>1</v></c>
                  </row>
                </sheetData></worksheet>
            """.trimIndent(),
        )
        ZipOutputStream(bytes).use { zip ->
            for ((name, content) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        val result = parseHohaiTimetable(ExcelWorkbookReader.read(bytes.toByteArray().inputStream()))
        val row = result.rows.single()
        assertEquals("课程表!H3", row.source)
        assertEquals("甲课", row.course.name)
        assertEquals(12, row.course.endPeriod)
        assertEquals(WeekPattern.Odd, row.course.weekRanges.single().pattern)
        assertNull(row.issue)
    }

    @Test(expected = WorkbookImportException::class)
    fun rejectsFilesWithInvalidSignatures() {
        ExcelWorkbookReader.read("not an Excel file".byteInputStream())
    }
}
