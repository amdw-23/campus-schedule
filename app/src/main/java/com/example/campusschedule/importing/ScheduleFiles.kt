package com.example.campusschedule.importing

import com.example.campusschedule.data.SemesterBackup
import com.example.campusschedule.data.SemesterConfig
import com.example.campusschedule.data.ImportTarget
import com.example.campusschedule.data.ScheduledCourse
import com.google.gson.GsonBuilder
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.JsonSerializer
import com.google.gson.Strictness
import java.io.InputStream
import java.nio.ByteBuffer
import java.time.DayOfWeek
import java.time.LocalDate

internal class ScheduleFileException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal data class ImportDraft(
    val source: ImportSource,
    val timetable: ImportedTimetable,
    val target: ImportTarget?,
    val backupSemester: SemesterConfig?,
    val emptyBackup: Boolean = false,
)

internal object ScheduleFiles {
    private const val VERSION = 1
    internal const val MAX_BACKUP_ROWS = 4096
    internal const val MAX_BACKUP_BYTES = 8 * 1024 * 1024
    private const val MAX_DRAFT_BYTES = 24 * 1024 * 1024
    private const val BACKUP = "campus-schedule-semester"
    private const val DRAFT = "campus-schedule-import-draft"

    private val gson = GsonBuilder().setStrictness(Strictness.STRICT)
        .registerTypeAdapter(LocalDate::class.java, JsonSerializer<LocalDate> { date, _, _ ->
            JsonPrimitive(date.toString())
        }).registerTypeAdapter(LocalDate::class.java, JsonDeserializer<LocalDate> { value, _, _ ->
            LocalDate.parse(value.asString)
        }).create()

    fun writeBackup(backup: SemesterBackup): ByteArray = encode(BACKUP, backup, MAX_BACKUP_BYTES) {
        validateBackup(backup)
    }

    fun readBackup(input: InputStream): SemesterBackup =
        decode(input, BACKUP, MAX_BACKUP_BYTES, SemesterBackup::class.java, ::validateBackup)

    fun writeDraft(draft: ImportDraft): ByteArray = encode(DRAFT, draft, MAX_DRAFT_BYTES) {
        validateDraft(draft)
    }

    fun readDraft(input: InputStream): ImportDraft =
        decode(input, DRAFT, MAX_DRAFT_BYTES, ImportDraft::class.java, ::validateDraft)

    private fun encode(format: String, value: Any, limit: Int, validate: () -> Unit): ByteArray {
        try {
            validate()
            val document = JsonObject().apply {
                addProperty("format", format)
                addProperty("version", VERSION)
                add("data", gson.toJsonTree(value))
            }
            return gson.toJson(document).toByteArray(Charsets.UTF_8).also {
                if (it.size > limit) throw ScheduleFileException("课表文件超过 ${limit / (1024 * 1024)} MiB。")
            }
        } catch (error: ScheduleFileException) {
            throw error
        } catch (error: Exception) {
            throw ScheduleFileException("课表数据包含无效字段或超出可保存的范围。", error)
        }
    }

    private fun <T> decode(
        input: InputStream, format: String, limit: Int, type: Class<T>, validate: (T) -> Unit,
    ): T = try {
        val bytes = input.readAtMost(limit, "课表文件超过 ${limit / (1024 * 1024)} MiB。")
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        val root = gson.fromJson(text, JsonElement::class.java).asJsonObject
        if (root.get("format") != JsonPrimitive(format)) throw ScheduleFileException("请选择正确类型的课表文件。")
        val version = root.get("version") as? JsonPrimitive
        if (version?.isNumber != true || version.asString != VERSION.toString()) {
            throw ScheduleFileException("当前版本无法读取此课表文件。")
        }
        val data = root.getAsJsonObject("data")
        gson.fromJson(data, type).also(validate)
    } catch (error: WorkbookImportException) {
        throw ScheduleFileException(error.message.orEmpty(), error)
    } catch (error: ScheduleFileException) {
        throw error
    } catch (error: Exception) {
        throw ScheduleFileException("课表文件损坏，或包含缺失、无效的字段。", error)
    }

    private fun validateSemester(config: SemesterConfig) {
        // Gson populates constructor-backed properties without running init.
        config.copy()
        require(config.id.isNotBlank() && config.name.isNotBlank())
        config.startDate?.let { require(it.year in 1..9999 && it.dayOfWeek == DayOfWeek.MONDAY) }
    }

    private fun validateBackup(backup: SemesterBackup) {
        validateSemester(backup.semester)
        require(backup.courses.size <= MAX_BACKUP_ROWS)
        for (course in backup.courses) {
            require(course.semesterId == backup.semester.id)
            validateCourseFields(course)
            // Legacy schedules may need corrections, which the restore preview exposes.
        }
    }

    private fun validateDraft(draft: ImportDraft) {
        val source = requireNotNull(draft.source)
        require((source == ImportSource.Backup) == (draft.backupSemester != null))
        require(!draft.emptyBackup || (source == ImportSource.Backup && draft.timetable.rows.isEmpty()))
        require(draft.timetable.periodCount in 12..24)
        require(draft.timetable.rows.size <= if (source == ImportSource.Backup) MAX_BACKUP_ROWS else MAX_IMPORT_ROWS)
        draft.target?.let {
            validateSemester(it.semester)
            require(it.restoreSettings == (source == ImportSource.Backup))
            require(!it.allowEmptyBackup || draft.emptyBackup)
        }
        draft.backupSemester?.let(::validateSemester)
        for (row in draft.timetable.rows) {
            requireNotNull(row.source)
            requireNotNull(row.original)
            row.warnings.forEach { requireNotNull(it) }
            validateCourseFields(row.course)
        }
    }

    private fun validateCourseFields(course: ScheduledCourse) {
        requireNotNull(course.name)
        requireNotNull(course.semesterId)
        requireNotNull(course.day)
        requireNotNull(course.color)
        for (range in course.weekRanges) requireNotNull(range.pattern)
    }
}
