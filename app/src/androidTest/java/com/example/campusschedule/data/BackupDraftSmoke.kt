package com.example.campusschedule.data

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.util.AtomicFile
import com.example.campusschedule.importing.ImportDraft
import com.example.campusschedule.importing.ImportDraftStore
import com.example.campusschedule.importing.ImportRow
import com.example.campusschedule.importing.ImportSource
import com.example.campusschedule.importing.ImportedTimetable
import com.example.campusschedule.importing.ScheduleFileException
import com.example.campusschedule.importing.ScheduleFiles
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID

internal class BackupDraftSmoke(private val test: Instrumentation) {
    private val context = test.targetContext
    private val config = SemesterConfig("backup-test", "跨年备份测试", LocalDate.of(2026, 12, 28), 53, 24)
    private val draftDirectory = context.filesDir.resolve("round-two-instrumentation-only")
    private val store = ImportDraftStore(draftDirectory)
    private val draft = ImportDraft(ImportSource.Backup,
        ImportedTimetable(null, null, 24, listOf(ImportRow("备份第 1 条", "测试原文", courses(1).single(),
            included = false, warnings = listOf("待核对")))),
        ImportTarget(config, true, restoreSettings = true), config)

    fun writeDraft(output: Bundle) {
        store.save(draft)
        val atomic = AtomicFile(File(draftDirectory, "import-draft.json"))
        atomic.startWrite().use { it.write("{ interrupted".toByteArray()) }
        check(store.load() == draft)
        output.putString("draft", "Atomic file retained the prior draft after a simulated interrupted write.")
    }

    fun reopenDraft(output: Bundle) {
        check(store.load() == draft)
        output.putString("draft", "Another process restored the same source, target, notes and row selection.")
    }

    fun invalidDraft(output: Bundle) {
        val atomic = AtomicFile(File(draftDirectory, "import-draft.json"))
        val good = ScheduleFiles.writeDraft(draft).toString(Charsets.UTF_8)
        for (invalid in listOf(good.dropLast(1), good.replace("\"version\":1", "\"version\":3"))) {
            val write = atomic.startWrite()
            write.write(invalid.toByteArray())
            atomic.finishWrite(write)
            check(runCatching { store.load() }.exceptionOrNull() is ScheduleFileException)
            check(atomic.baseFile.isFile)
        }
        store.clear()
        check(store.load() == null)
        output.putString("draft", "Corrupt and unsupported documents were preserved until explicit discard.")
    }

    suspend fun transactions(output: Bundle) = withDatabase { database, repository ->
        check(repository.saveSemester(config, false) == null)
        val original = courses(1).single().copy(name = "旧课")
        check(repository.save(original) == SaveCourseResult.Saved)
        val saved = checkNotNull(repository.exportSemester(config.id))
        val changed = config.copy(name = "恢复后的学期", startDate = LocalDate.of(2027, 1, 4))
        val sample = courses(2)
        val gapped = sample[0].copy(
            weekRanges = listOf(CourseWeekRange(3, 4, WeekPattern.Unknown), CourseWeekRange(6, 8, WeekPattern.Unknown)),
        )
        val weekFive = sample[1].copy(
            name = "事务失败测试", startPeriod = gapped.startPeriod, endPeriod = gapped.endPeriod,
            weekRanges = listOf(CourseWeekRange(5, 5, WeekPattern.Unknown)),
            location = "南楼 101", building = "南楼", classroom = "101",
        )
        val replacement = listOf(gapped, weekFive)
        val target = ImportTarget(changed, create = false, restoreSettings = true)
        val candidates = replacement.mapIndexed(::ImportCandidate)
        check(repository.reviewImport(target, ImportMode.Append, candidates, null, null) == null)
        val review = checkNotNull(repository.reviewImport(target, ImportMode.Replace, candidates, null, null))
        check(review.canCommit && review.existingCount == 1)
        check(repository.exportSemester(config.id) == saved)
        val sqlite = database.openHelper.writableDatabase
        sqlite.execSQL("CREATE TRIGGER test_fail_restore BEFORE INSERT ON courses WHEN NEW.name = '事务失败测试' " +
            "BEGIN SELECT RAISE(ABORT, 'fixture failure'); END")
        check(runCatching { repository.commitImport(review) }.isFailure)
        check(repository.exportSemester(config.id) == saved)
        sqlite.execSQL("DROP TRIGGER test_fail_restore")

        check(repository.save(original.copy(name = "新增", startPeriod = 3, endPeriod = 3)) == SaveCourseResult.Saved)
        check(repository.commitImport(review) == ImportCommitResult.ReviewChanged)
        val fresh = checkNotNull(repository.reviewImport(target, ImportMode.Replace, candidates, null, null))
        check(repository.commitImport(fresh) is ImportCommitResult.Applied)
        val actual = checkNotNull(repository.exportSemester(config.id))
        check(actual.semester == changed)
        check(actual.courses.map { it.copy(id = 0) }.toSet() == replacement.toSet())
        val repeated = checkNotNull(repository.reviewImport(target, ImportMode.Replace, candidates, null, null))
        check(repeated.unchanged && !repeated.canCommit)
        val duplicate = checkNotNull(repository.reviewImport(ImportTarget(changed, false), ImportMode.Append,
            candidates, null, null))
        check(duplicate.duplicates.size == 2 && !duplicate.canCommit)
        val file = ScheduleFiles.writeBackup(actual)
        val decoded = ScheduleFiles.readBackup(file.inputStream())
        val copy = decoded.semester.copy(id = "backup-test-copy", name = "恢复副本")
        val copyReview = checkNotNull(repository.reviewImport(ImportTarget(copy, true, restoreSettings = true),
            ImportMode.Append, decoded.courses.mapIndexed(::ImportCandidate), null, null))
        check(copyReview.canCommit && copyReview.accepted.size == 2)
        check(repository.commitImport(copyReview) is ImportCommitResult.Applied)
        val restored = checkNotNull(repository.exportSemester(copy.id))
        check(restored.semester == copy)
        check(restored.courses.map { it.copy(id = 0, semesterId = config.id) }.toSet() == replacement.toSet())
        val verified = restored.courses.single { it.name == gapped.name }
        check((1..10).filter(verified::occursIn) == listOf(3, 4, 6, 7, 8))
        check(verified.building == "北楼" && verified.classroom == "101")
        val other = restored.courses.single { it.name == weekFive.name }
        check((1..10).filter(other::occursIn) == listOf(5))
        check(other.building == "南楼" && other.classroom == "101")
        check(repository.exportSemester(config.id) == actual)
        output.putString("backup", "Preview is read-only. Mid-insert failure rolled back settings and courses. Stale previews rejected.")
        output.putString("backup-roundtrip", "Restored a new semester: exact gapped weeks, two buildings sharing room 101, original unchanged.")
    }

    suspend fun benchmark(output: Bundle) = withDatabase { _, repository ->
        val runtime = Runtime.getRuntime()
        for (size in listOf(32, 256, 1024, 4096)) {
            val term = config.copy(id = "bench-$size")
            val sample = SemesterBackup(term, courses(size).map { it.copy(semesterId = term.id) })
            val memoryBefore = runtime.totalMemory() - runtime.freeMemory()
            val start = SystemClock.elapsedRealtime()
            val bytes = ScheduleFiles.writeBackup(sample)
            val decoded = ScheduleFiles.readBackup(bytes.inputStream())
            val parsed = SystemClock.elapsedRealtime()
            val review = checkNotNull(repository.reviewImport(ImportTarget(term, true, restoreSettings = true),
                ImportMode.Append, decoded.courses.mapIndexed(::ImportCandidate), null, null))
            val reviewed = SystemClock.elapsedRealtime()
            check(review.accepted.size == size && review.canCommit)
            check(repository.commitImport(review) is ImportCommitResult.Applied)
            val committed = SystemClock.elapsedRealtime()
            check(repository.exportSemester(term.id)?.courses?.size == size)
            val read = SystemClock.elapsedRealtime()
            val memoryAfter = runtime.totalMemory() - runtime.freeMemory()
            output.putString("rows$size", "bytes=${bytes.size} codecMs=${parsed - start} reviewMs=${reviewed - parsed} " +
                "commitMs=${committed - reviewed} snapshotMs=${read - committed} heapDeltaKiB=${(memoryAfter - memoryBefore) / 1024}")
        }
    }

    private fun courses(size: Int): List<ScheduledCourse> = List(size) { i ->
        val week = i / 168 + 1
        val period = i % 24 + 1
        ScheduledCourse(semesterId = config.id, name = "模拟课 ${i + 1}", teacher = "测试老师", location = "北楼 101",
            day = DayOfWeek.of(i % 168 / 24 + 1), startPeriod = period, endPeriod = period,
            weekRanges = listOf(CourseWeekRange(week, week)), color = CourseColor.Blue, building = "北楼",
            classroom = "101", sourceWarnings = """["测试"]""")
    }

    private suspend fun withDatabase(block: suspend (ScheduleDatabase, RoomScheduleRepository) -> Unit) {
        val name = "round-two-instrumentation-${UUID.randomUUID()}.db"
        val database = ScheduleDatabase.open(context, name)
        try {
            block(database, RoomScheduleRepository(database))
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }
}
