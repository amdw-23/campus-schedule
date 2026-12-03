package com.example.campusschedule.data

import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.example.campusschedule.MainActivity
import com.example.campusschedule.importing.BrowserJsonTimetableReader
import com.example.campusschedule.importing.ImportSource
import com.example.campusschedule.importing.ScheduleImportViewModel
import com.example.campusschedule.importing.toImportDraft
import com.example.campusschedule.ui.schedule.ScheduleUiState
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal class BrowserJsonImportSmoke(private val test: Instrumentation) {
    private val repository = RoomScheduleRepository(ScheduleDatabase.getInstance(test.targetContext))
    private val fixtureName = "CampusSchedule-JSON-QA.json"
    private val target = SemesterConfig("qa-browser-json", "JSON 验收学期", LocalDate.of(2026, 9, 7), 18,
        academicTerm = "2026-2027-1")
    private val other = target.copy(id = "qa-other-semester", name = "其他验收学期", academicTerm = "2026-2027-2")

    suspend fun importFromPicker(output: Bundle) {
        check(repository.observeCourses(target.id).first().isEmpty()) { "Use a clean dedicated QA installation." }
        check(repository.saveSemester(target, false) == null)
        check(repository.saveSemester(other, false) == null)
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            selectJson()
            awaitText("共识别 19 项，已选 19 项。")
            awaitText("源警告：单双周未标注")
            click("查看详情")
            awaitText("原始警告：\nNO_EXPLICIT_WEEK_PARITY")
            click("关闭详情")
            click("使用推荐学期 · " + target.name)
            awaitText("目标学期 · " + target.name)
            click("检查重复与冲突")
            awaitText("可导入 19 项 · 重复 0 项 · 待处理 0 项")
            check(repository.observeCourses(target.id).first().isEmpty())
            click("确认导入")
            awaitText("确认追加课程？")
            click("追加并导入")
            awaitText("我的课表")
            awaitText(target.name)
            val stored = verifyRecords()
            output.putString("ui", "Main screen -> system picker -> preview -> explicit semester -> append confirmation -> refreshed timetable.")

            selectJson()
            awaitText("共识别 19 项，已选 19 项。")
            click("使用推荐学期 · " + target.name)
            click("检查重复与冲突")
            awaitText("可导入 0 项 · 重复 19 项 · 待处理 0 项")
            check(repository.observeCourses(target.id).first() == stored)
            click("返回课表")

            val example = stored.single { it.day == DayOfWeek.TUESDAY && it.startPeriod == 1 }
            verifyConflictAndRecheck(example)
            output.putString("result", "19/19, three noncontinuous schedules, 22 Unknown ranges, metadata and original warnings preserved.")
            output.putString("duplicates", "Second import reported 19 duplicates and left all stored rows unchanged.")
            output.putString("conflicts", "Week 4 conflicts; week 5 excluded from displayed courses and allows a parallel candidate. A stale review could not commit.")
        } finally {
            test.runOnMainSync { activity.finish() }
        }
    }

    suspend fun verifyReopen(output: Bundle) {
        verifyRecords()
        output.putString("persistedJson", "Fresh process read 19 records, all original metadata, exact weeks and selected semester.")
    }

    suspend fun verifyOtherSources(output: Bundle) {
        val files = test.targetContext.filesDir
        val resolver = test.targetContext.contentResolver
        val viewModel = ScheduleImportViewModel(repository)
        val validJson = files.resolve(fixtureName)
        val invalidJson = kotlin.io.path.createTempFile(files.toPath(), "campus-invalid-", ".json").toFile()
        try {
            invalidJson.writeText("""{"schemaVersion":1,"courses":[""")
            withContext(Dispatchers.Main) {
                viewModel.readFile(resolver, Uri.fromFile(validJson), ImportSource.Json)
            }
            val draft = checkNotNull(withTimeout(30_000) { viewModel.state.first { !it.busy } }.timetable)
            withContext(Dispatchers.Main) {
                viewModel.readFile(resolver, Uri.fromFile(invalidJson), ImportSource.Json)
            }
            val kept = withTimeout(30_000) { viewModel.state.first { !it.busy } }
            check(kept.timetable == draft && kept.error.orEmpty().contains("已保留上一次导入草稿"))
            output.putString("jsonRetry", "Malformed replacement file kept the previous draft and showed recovery guidance.")
        } finally {
            invalidJson.delete()
        }
        withContext(Dispatchers.Main) {
            viewModel.readFile(resolver, Uri.fromFile(files.resolve("Excel-QA.xls")), ImportSource.Excel)
        }
        val excel = withTimeout(60_000) { viewModel.state.first { !it.busy } }
        check(excel.error == null && excel.timetable?.rows?.isNotEmpty() == true) {
            "Excel was not parsed: " + excel.error
        }
        output.putInt("excelPreview", checkNotNull(excel.timetable).rows.size)
        withContext(Dispatchers.Main) {
            viewModel.readImage(resolver, Uri.fromFile(files.resolve("OCR-QA.png")))
        }
        val image = withTimeout(150_000) { viewModel.state.first { !it.busy } }
        check(image.error == null && image.photo != null && image.timetable?.rows?.isNotEmpty() == true) {
            "OCR was not parsed: " + image.error
        }
        output.putInt("ocrPreview", checkNotNull(image.timetable).rows.size)
    }

    private suspend fun verifyRecords(): List<ScheduledCourse> {
        val all = repository.observeCourses(target.id).first()
        check(repository.observeSemesters().first().first() == target)
        check(all.size == 19)
        val fixture = test.targetContext.filesDir.resolve(fixtureName)
        val draft = fixture.inputStream().use(BrowserJsonTimetableReader::read).toImportDraft()
        check(draft.rows.all { it.included })
        val expected = draft.rows.map { it.course.copy(semesterId = target.id) }
        check(all.map { it.copy(id = 0) }.toSet() == expected.toSet())
        check(all.all { it.building != null && it.classroom != null && it.sourceWarnings == """["NO_EXPLICIT_WEEK_PARITY"]""" })
        check(all.flatMap { it.weekRanges }.let { ranges -> ranges.size == 22 && ranges.all { it.pattern == WeekPattern.Unknown } })
        val withGaps = all.map { course -> (1..target.weekCount).filter(course::occursIn) }
            .filter { it.last() - it.first() + 1 != it.size }
        check(withGaps.toSet() == setOf(listOf(3,4,6,7,8), listOf(1,2,3,4,6), listOf(4,7,8,9)))
        val monday = checkNotNull(target.startDate).plusWeeks(4)
        val state = ScheduleUiState(date = monday, today = monday, semester = target, allCourses = all)
        val courseWithGap = all.single { it.day == DayOfWeek.TUESDAY && it.startPeriod == 1 }
        check(courseWithGap !in state.courses)
        return all
    }

    private suspend fun verifyConflictAndRecheck(example: ScheduledCourse) {
        val conflict = example.copy(id = 0, name = "验收冲突", weekRanges = listOf(CourseWeekRange(4, 4, WeekPattern.Even)))
        val gap = conflict.copy(name = "验收空档", weekRanges = listOf(CourseWeekRange(5, 5)))
        val importTarget = ImportTarget(target, false)
        val blocked = checkNotNull(repository.reviewImport(importTarget, ImportMode.Append,
            listOf(ImportCandidate(0, conflict)), target.academicTerm, null))
        check(!blocked.canCommit && blocked.errors.single().message.contains("冲突"))
        val available = checkNotNull(repository.reviewImport(importTarget, ImportMode.Append,
            listOf(ImportCandidate(0, gap)), target.academicTerm, null))
        check(available.canCommit)
        check(repository.save(gap.copy(name = "验收事务并发变更")) == SaveCourseResult.Saved)
        try {
            check(repository.commitImport(available) == ImportCommitResult.ReviewChanged)
        } finally {
            val saved = repository.observeCourses(target.id).first().single { it.name == "验收事务并发变更" }
            check(repository.delete(target.id, saved.id))
        }
        check(repository.observeCourses(target.id).first().size == 19)
    }

    private fun selectJson() {
        click("导入")
        awaitText("导入 Excel")
        awaitText("导入图片")
        click("导入 JSON")
        click("选择 JSON 文件")
        if (findSoon(timeout = 2500) { it.text?.toString() == fixtureName } == null) {
            val drawer = requireNotNull(findSoon {
                it.contentDescription?.toString() in setOf("Show roots", "显示根目录", "打开导航抽屉", "Open navigation drawer")
            }) { "File picker navigation button is missing." }
            clickNode(drawer)
            click("Downloads", "下载内容", "下载")
        }
        click(fixtureName)
    }

    private fun click(vararg names: String) = clickNode(awaitText(*names))

    private fun clickNode(node: AccessibilityNodeInfo) {
        val clickable = generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
        check(clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
            "Could not click: " + (node.text ?: node.contentDescription)
        }
    }

    private fun awaitText(vararg names: String) =
        requireNotNull(findSoon { node -> names.any { name -> node.text?.toString() == name } }) {
            "Control or text not found: " + names.joinToString("/")
        }

    private fun findSoon(timeout: Long = 9000, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + timeout
        do {
            find(test.uiAutomation.rootInActiveWindow, predicate)?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        return null
    }

    private fun find(root: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (root == null) return null
        if (root.isVisibleToUser && predicate(root)) return root
        for (i in 0 until root.childCount) find(root.getChild(i), predicate)?.let { return it }
        return null
    }
}
