package com.example.campusschedule.importing

import com.example.campusschedule.data.CourseColor
import com.example.campusschedule.data.CourseWeekRange
import com.example.campusschedule.data.ImportTarget
import com.example.campusschedule.data.ScheduledCourse
import com.example.campusschedule.data.SemesterBackup
import com.example.campusschedule.data.SemesterConfig
import com.example.campusschedule.data.WeekPattern
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleFilesTest {
    private val semester = SemesterConfig("fixture", "跨年学期", LocalDate.of(2026, 12, 28), 18, 24, "2026-2027-1", "测试学校")
    private val course = ScheduledCourse(
        19, semester.id, "测试课程", "张老师、赵老师", "北教 101", DayOfWeek.SUNDAY, 22, 24,
        listOf(CourseWeekRange(1, 5, WeekPattern.Odd), CourseWeekRange(8, 10, WeekPattern.Even),
            CourseWeekRange(13, 14, WeekPattern.Unknown)), CourseColor.Green, "北教", "101", """["核对周次"]""",
    )

    @Test
    fun roundTripsAllSemesterAndCourseFieldsIncludingAnEmptyLegacySemester() {
        val full = SemesterBackup(semester, listOf(course))
        val legacy = SemesterBackup(semester.copy(startDate = null), emptyList())
        for (backup in listOf(full, legacy)) {
            val bytes = ScheduleFiles.writeBackup(backup)
            assertEquals(backup, ScheduleFiles.readBackup(bytes.inputStream()))
        }
    }

    @Test
    fun draftRetainsUnresolvedRowsAndTargetButDoesNotRestoreAReview() {
        val invalid = course.copy(id = 0, startPeriod = 0, weekRanges = emptyList())
        val table = ImportedTimetable(semester.academicTerm, semester.school, 24,
            listOf(ImportRow("JSON 第 1 条", "原始文本", invalid, missingDay = true, issue = "待核对",
                included = false, warnings = listOf("不可靠"))))
        for (source in listOf(ImportSource.Json, ImportSource.Excel, ImportSource.Image)) {
            val draft = ImportDraft(source, table, ImportTarget(semester, true), null)
            val bytes = ScheduleFiles.writeDraft(draft)
            assertEquals(draft, ScheduleFiles.readDraft(bytes.inputStream()))
            assertThrows(ScheduleFileException::class.java) { ScheduleFiles.readBackup(bytes.inputStream()) }
        }
    }

    @Test
    fun refusesCorruptIncompatibleOrOversizedDocuments() {
        val good = ScheduleFiles.writeBackup(SemesterBackup(semester, listOf(course))).toString(Charsets.UTF_8)
        val invalid = listOf(
            good.dropLast(1),
            good.replace("\"version\":1", "\"version\":2"),
            good.replace("\"day\":\"SUNDAY\"", "\"day\":\"BAD\""),
            good.replace("\"semesterId\":\"fixture\"", "\"semesterId\":\"other\""),
            good.replace("\"periodCount\":24", "\"periodCount\":25"),
            good.replace("\"weekRanges\":[", "\"weekRanges\":null,\"extra\":["),
        )
        for (document in invalid) {
            assertThrows(ScheduleFileException::class.java) { ScheduleFiles.readBackup(document.byteInputStream()) }
        }
        val long = ByteArray(ScheduleFiles.MAX_BACKUP_BYTES + 1)
        val error = assertThrows(ScheduleFileException::class.java) { ScheduleFiles.readBackup(long.inputStream()) }
        assertTrue(error.message.orEmpty().contains("8 MiB"))
    }

    @Test
    fun bundledBrowserAndAndroidContractRetainsPartialDiagnostics() {
        val file = checkNotNull(javaClass.getResourceAsStream("/fixtures/hohai-synthetic.json"))
        val table = file.use(BrowserJsonTimetableReader::read).toImportDraft()
        assertEquals(7, table.rows.size)
        assertEquals(6, table.rows.count { it.included })
        assertEquals(listOf(3, 4, 6, 7, 8), (1..10).filter(table.rows[1].course::occursIn))
        assertTrue(table.rows.last().issue.orEmpty().contains("不连续"))
        assertEquals("实验楼101", table.rows[4].course.classroom)
        assertEquals("实验楼102", table.rows[5].course.classroom)
    }
}
