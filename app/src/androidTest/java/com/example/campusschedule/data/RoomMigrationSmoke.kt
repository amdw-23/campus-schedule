package com.example.campusschedule.data

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Rect
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import com.example.campusschedule.MainActivity
import com.example.campusschedule.ui.schedule.CourseEditorScreen
import com.example.campusschedule.ui.schedule.EditStatus
import com.example.campusschedule.ui.theme.ScheduleTheme
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Run write and reopen as separate instrumentations on a test emulator. */
class RoomMigrationSmoke : Instrumentation() {
    private var phase = "write"

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        phase = arguments.getString("phase", "write")
        start()
    }

    override fun onStart() {
        val output = Bundle().apply {
            putString("phase", phase)
            putInt("pid", Process.myPid())
        }
        val result = runCatching {
            runBlocking {
                when (phase) {
                    "write" -> verifyMigrationAndSave(output)
                    "reopen" -> verifyReopen(output)
                    "legacy-v1" -> verifyVersionOneMigration(output)
                    "draft-write" -> BackupDraftSmoke(this@RoomMigrationSmoke).writeDraft(output)
                    "draft-reopen" -> BackupDraftSmoke(this@RoomMigrationSmoke).reopenDraft(output)
                    "draft-invalid" -> BackupDraftSmoke(this@RoomMigrationSmoke).invalidDraft(output)
                    "backup-transactions" -> BackupDraftSmoke(this@RoomMigrationSmoke).transactions(output)
                    "backup-benchmark" -> BackupDraftSmoke(this@RoomMigrationSmoke).benchmark(output)
                    "json-ui" -> BrowserJsonImportSmoke(this@RoomMigrationSmoke).importFromPicker(output)
                    "json-reopen" -> BrowserJsonImportSmoke(this@RoomMigrationSmoke).verifyReopen(output)
                    "source-regression" -> BrowserJsonImportSmoke(this@RoomMigrationSmoke).verifyOtherSources(output)
                    else -> error("Unknown test phase: $phase")
                }
            }
        }
        result.exceptionOrNull()?.let { failure ->
            output.putString("failure", failure.stackTraceToString())
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, output)
    }

    private suspend fun verifyMigrationAndSave(output: Bundle) {
        seedVersionTwo()
        val database = ScheduleDatabase.open(targetContext, TEST_DATABASE)
        try {
            val repository = RoomScheduleRepository(database)
            verifyLegacyRows(repository)
            verifyVersionAndColumns()
            output.putString("migration", "Room 2 -> 3: 2 semesters, 2 courses and 4 ordered ranges preserved.")

            check(repository.save(newCourse) == SaveCourseResult.Saved)
            val saved = readNewCourse(repository)
            check(saved.copy(id = 0) == newCourse)
            check(saved.id > oldCourses.maxOf { it.id })
            verifyUnknown(saved)

            val conflict = repository.save(newCourse.copy(name = "重叠测试", weekRanges = listOf(
                CourseWeekRange(4, 4, WeekPattern.Even),
            )))
            check(conflict is SaveCourseResult.Conflict && conflict.courses.single().id == saved.id)
            val gap = newCourse.copy(name = "空档测试", weekRanges = listOf(CourseWeekRange(5, 5)))
            check(repository.save(gap) == SaveCourseResult.Saved)
            val savedGap = repository.observeCourses(primary.id).first().single { it.name == gap.name }
            check(repository.delete(primary.id, savedGap.id))
            output.putString("unknown", "Unknown round trip, conflict at week 4 and empty gap at week 5 passed.")

            val edited = submitEditor(saved)
            check(edited == editedVersion(saved))
            check(repository.save(edited) == SaveCourseResult.Saved)
            val updated = readNewCourse(repository, edited.name)
            check(updated == edited)
            output.putString("editor", "Actual editor updated name, teacher, location and color, keeping all source fields.")
        } finally {
            database.close()
        }
    }

    private suspend fun verifyReopen(output: Bundle) {
        check(targetContext.getDatabasePath(TEST_DATABASE).isFile)
        val database = ScheduleDatabase.open(targetContext, TEST_DATABASE)
        try {
            val repository = RoomScheduleRepository(database)
            verifyLegacyRows(repository)
            verifyVersionAndColumns()
            val saved = readNewCourse(repository, EDITED_NAME)
            check(saved.copy(id = 0) == editedVersion(newCourse))
            verifyUnknown(saved)
            output.putString("persisted", "Fresh process reopened Room v3 and verified the edited course, legacy rows and ordered week ranges.")
        } finally {
            database.close()
        }
    }

    private suspend fun verifyLegacyRows(repository: RoomScheduleRepository) {
        check(repository.observeSemesters().first() == listOf(primary, secondary))
        for (semester in listOf(primary, secondary)) {
            val legacyIds = oldCourses.map { it.id }
            val rows = repository.observeCourses(semester.id).first().filter { it.id in legacyIds }
            check(rows == oldCourses.filter { it.semesterId == semester.id })
            check(rows.all { it.building == null && it.classroom == null && it.sourceWarnings == null })
        }
    }

    private fun verifyVersionAndColumns(databaseName: String = TEST_DATABASE) {
        val path = targetContext.getDatabasePath(databaseName).path
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { sqlite ->
            check(sqlite.version == 3)
            val columns = mutableSetOf<String>()
            sqlite.rawQuery("PRAGMA table_info(courses)", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(cursor.getColumnIndexOrThrow("name"))
                    columns.add(name)
                    if (name in setOf("building", "classroom", "sourceWarnings")) {
                        check(cursor.getString(cursor.getColumnIndexOrThrow("type")) == "TEXT")
                        check(cursor.getInt(cursor.getColumnIndexOrThrow("notnull")) == 0)
                        check(cursor.isNull(cursor.getColumnIndexOrThrow("dflt_value")))
                    }
                }
            }
            check(columns.containsAll(listOf("location", "building", "classroom", "sourceWarnings")))
        }
    }

    private fun verifyUnknown(course: ScheduledCourse) {
        check(course.weekRanges == newCourse.weekRanges)
        check((1..10).filter(course::occursIn) == listOf(3, 4, 6, 7, 8))
        check(course.weekRanges.all { it.pattern == WeekPattern.Unknown })
    }

    private suspend fun readNewCourse(repository: RoomScheduleRepository, name: String = newCourse.name) =
        repository.observeCourses(primary.id).first().single { it.name == name }

    private suspend fun verifyVersionOneMigration(output: Bundle) {
        val databaseName = "room-v1-instrumentation-${UUID.randomUUID()}.db"
        val range = CourseWeekRange(3, 7, WeekPattern.Odd)
        val legacy = oldCourses.first().copy(semesterId = SemesterConfig.Default.id, weekRanges = listOf(range))
        try {
            seedDatabase(databaseName, 1) { sqlite ->
                sqlite.execSQL(
                    "INSERT INTO courses (id, semesterId, name, teacher, location, day, startPeriod, endPeriod, " +
                        "startWeek, endWeek, weekPattern, color) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>(legacy.id, legacy.semesterId, legacy.name, legacy.teacher, legacy.location,
                        legacy.day.name, legacy.startPeriod, legacy.endPeriod, range.startWeek, range.endWeek,
                        range.pattern.name, legacy.color.name),
                )
            }
            val database = ScheduleDatabase.open(targetContext, databaseName)
            try {
                val repository = RoomScheduleRepository(database)
                check(repository.observeSemesters().first() == listOf(SemesterConfig.Default))
                check(repository.observeCourses(legacy.semesterId).first() == listOf(legacy))
                val configured = SemesterConfig.Default.copy(startDate = LocalDate.of(2026, 12, 28), weekCount = 8)
                check(repository.saveSemester(configured, confirmLegacyWeeks = false) != null)
                check(repository.observeSemesters().first() == listOf(SemesterConfig.Default))
                check(repository.saveSemester(configured, confirmLegacyWeeks = true) == null)
                check(repository.observeSemesters().first() == listOf(configured))
                check(repository.observeCourses(legacy.semesterId).first() == listOf(legacy))
                verifyVersionAndColumns(databaseName)
                output.putString("legacy", "Room 1 -> 3 preserves the course and odd weeks. Semester activation requires confirmation.")
            } finally {
                database.close()
            }
        } finally {
            targetContext.deleteDatabase(databaseName)
        }
    }

    private fun seedVersionTwo() {
        targetContext.deleteDatabase(TEST_DATABASE)
        seedDatabase(TEST_DATABASE, 2) { sqlite ->
            for (semester in listOf(primary, secondary)) {
                sqlite.execSQL(
                    "INSERT INTO semesters (id, name, startDateEpochDay, weekCount, periodCount, academicTerm, school, selected) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>(semester.id, semester.name, semester.startDate?.toEpochDay(), semester.weekCount,
                        semester.periodCount, semester.academicTerm, semester.school, if (semester == primary) 1 else 0),
                )
            }
            for (course in oldCourses) {
                sqlite.execSQL(
                    "INSERT INTO courses (id, semesterId, name, teacher, location, day, startPeriod, endPeriod, color) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>(course.id, course.semesterId, course.name, course.teacher, course.location, course.day.name,
                        course.startPeriod, course.endPeriod, course.color.name),
                )
                course.weekRanges.forEachIndexed { position, range ->
                    sqlite.execSQL(
                        "INSERT INTO course_week_ranges (courseId, position, startWeek, endWeek, pattern) VALUES (?, ?, ?, ?, ?)",
                        arrayOf<Any>(course.id, position, range.startWeek, range.endWeek, range.pattern.name),
                    )
                }
            }
        }
    }

    private fun seedDatabase(databaseName: String, version: Int, insert: (SQLiteDatabase) -> Unit) {
        val path = targetContext.getDatabasePath(databaseName)
        check(path.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        val document = context.assets.open("com.example.campusschedule.data.ScheduleDatabase/$version.json")
            .bufferedReader().use { JSONObject(it.readText()) }
        val schema = document.getJSONObject("database")
        check(schema.getInt("version") == version)
        SQLiteDatabase.openOrCreateDatabase(path, null).use { sqlite ->
            sqlite.setForeignKeyConstraintsEnabled(true)
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                sqlite.execSQL(entity.getString("createSql").replace(TABLE_NAME_PLACEHOLDER, table))
                val indices = entity.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) {
                    sqlite.execSQL(indices.getJSONObject(j).getString("createSql").replace(TABLE_NAME_PLACEHOLDER, table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) sqlite.execSQL(setup.getString(i))
            sqlite.version = version
            insert(sqlite)
        }
    }

    private fun submitEditor(course: ScheduledCourse): ScheduledCourse {
        val saved = LinkedBlockingQueue<ScheduledCourse>()
        val intent = Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = startActivitySync(intent) as MainActivity
        try {
            runOnMainSync {
                activity.setContent {
                    ScheduleTheme {
                        CourseEditorScreen(
                            course, primary, 1, EditStatus(),
                            onCancel = {}, onFieldChanged = {}, onSave = { saved.offer(it) }, onDelete = null,
                        )
                    }
                }
            }
            setText(course.name, EDITED_NAME)
            setText(requireNotNull(course.teacher), EDITED_TEACHER)
            setText(requireNotNull(course.location), EDITED_LOCATION)
            clickColor("绿色")
            clickText("保存")
            return checkNotNull(saved.poll(5, TimeUnit.SECONDS)) { "Course editor did not invoke onSave." }
        } finally {
            runOnMainSync { activity.finish() }
        }
    }

    private fun setText(previous: String, next: String) {
        val field = awaitNode(previous) { it.isEditable && it.text?.toString() == previous }
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next) }
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) { "Could not update $previous." }
        awaitNode(next) { it.isEditable && it.text?.toString() == next }
    }

    private fun clickColor(text: String) {
        repeat(5) {
            val root = uiAutomation.rootInActiveWindow
            val chip = findNode(root) { it.isVisibleToUser && it.text?.toString() == text }
            if (chip != null) {
                clickNode(chip)
                return
            }
            val area = Rect()
            checkNotNull(root).getBoundsInScreen(area)
            val downTime = SystemClock.uptimeMillis()
            val x = area.exactCenterX()
            val start = area.top + area.height() * 0.78f
            val end = area.top + area.height() * 0.34f
            fun send(action: Int, y: Float) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
                try {
                    sendPointerSync(event)
                } finally {
                    event.recycle()
                }
            }
            send(MotionEvent.ACTION_DOWN, start)
            for (step in 1..10) {
                SystemClock.sleep(24)
                send(MotionEvent.ACTION_MOVE, start + (end - start) * step / 10)
            }
            send(MotionEvent.ACTION_UP, end)
            SystemClock.sleep(350)
        }
        error("Editor color not found: $text")
    }

    private fun clickText(text: String) = clickNode(awaitNode(text) { it.isVisibleToUser && it.text?.toString() == text })

    private fun clickNode(node: AccessibilityNodeInfo) {
        val target = generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
        check(target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Could not click editor control." }
    }

    private fun awaitNode(description: String, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            findNode(uiAutomation.rootInActiveWindow, matches)?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Editor control not found: $description")
    }

    private fun findNode(root: AccessibilityNodeInfo?, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (root == null || matches(root)) return root
        for (i in 0 until root.childCount) findNode(root.getChild(i), matches)?.let { return it }
        return null
    }

    private fun editedVersion(course: ScheduledCourse) =
        course.copy(name = EDITED_NAME, teacher = EDITED_TEACHER, location = EDITED_LOCATION, color = CourseColor.Green)

    private companion object {
        const val TEST_DATABASE = "room-v3-instrumentation-only.db"
        const val TABLE_NAME_PLACEHOLDER = "\${TABLE_NAME}"
        const val EDITED_NAME = "测试课程已编辑"
        const val EDITED_TEACHER = "新测试教师"
        const val EDITED_LOCATION = "新显示地点"
        val primary = SemesterConfig("fixture-primary", "旧学期一", LocalDate.of(2026, 9, 7), 19, 12, "2026-2027-1", "测试学校")
        val secondary = SemesterConfig("fixture-secondary", "旧学期二", null, 20, 14)
        val oldCourses = listOf(
            ScheduledCourse(
                41, primary.id, "旧课程一", "旧教师", "旧地点", DayOfWeek.MONDAY, 1, 2,
                listOf(CourseWeekRange(3, 4), CourseWeekRange(6, 9, WeekPattern.Odd),
                    CourseWeekRange(10, 12, WeekPattern.Even)), CourseColor.Violet,
            ),
            ScheduledCourse(
                42, secondary.id, "旧课程二", null, null, DayOfWeek.SUNDAY, 13, 14,
                listOf(CourseWeekRange(2, 4)), CourseColor.Pink,
            ),
        )
        val newCourse = ScheduledCourse(
            semesterId = primary.id,
            name = "测试课程",
            teacher = "测试教师",
            location = "显示地点",
            day = DayOfWeek.THURSDAY,
            startPeriod = 5,
            endPeriod = 6,
            weekRanges = listOf(CourseWeekRange(3, 4, WeekPattern.Unknown), CourseWeekRange(6, 8, WeekPattern.Unknown)),
            color = CourseColor.Blue,
            building = "教学楼 A",
            classroom = "A-303",
            sourceWarnings = """["NO_EXPLICIT_WEEK_PARITY","保留原警告"]""",
        )
    }
}
