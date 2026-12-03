package com.example.campusschedule.data

import androidx.room.withTransaction
import java.time.DayOfWeek
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface ScheduleRepository {
    fun observeSemesters(): Flow<List<SemesterConfig>>
    fun observeCourses(semesterId: String): Flow<List<ScheduledCourse>>
    suspend fun selectSemester(semesterId: String): Boolean
    suspend fun saveSemester(semester: SemesterConfig, confirmLegacyWeeks: Boolean): String?
    suspend fun save(course: ScheduledCourse): SaveCourseResult
    suspend fun delete(semesterId: String, courseId: Long): Boolean
    suspend fun reviewImport(
        target: ImportTarget,
        mode: ImportMode,
        candidates: List<ImportCandidate>,
        academicTerm: String?,
        school: String?,
    ): ImportReview?
    suspend fun commitImport(review: ImportReview): ImportCommitResult
    suspend fun exportSemester(semesterId: String): SemesterBackup?
}

data class SemesterBackup(val semester: SemesterConfig, val courses: List<ScheduledCourse>)

sealed interface SaveCourseResult {
    data object Saved : SaveCourseResult
    data object Missing : SaveCourseResult
    data class Invalid(val message: String) : SaveCourseResult
    data class Conflict(val courses: List<ScheduledCourse>) : SaveCourseResult
}

class RoomScheduleRepository(private val database: ScheduleDatabase) : ScheduleRepository {
    private val courses = database.courseDao()
    private val semesters = database.semesterDao()

    override fun observeSemesters() = semesters.observeAll().map { rows -> rows.map { it.toConfig() } }

    override fun observeCourses(semesterId: String) =
        courses.observeAll(semesterId).map { rows -> rows.map { it.toCourse() } }

    override suspend fun exportSemester(semesterId: String): SemesterBackup? = database.withTransaction {
        val semester = semesters.find(semesterId)?.toConfig() ?: return@withTransaction null
        SemesterBackup(semester, courses.readAll(semesterId).map { it.toCourse() })
    }

    override suspend fun selectSemester(semesterId: String): Boolean = database.withTransaction {
        if (semesters.find(semesterId) == null) return@withTransaction false
        semesters.select(semesterId)
        true
    }

    override suspend fun saveSemester(semester: SemesterConfig, confirmLegacyWeeks: Boolean): String? =
        database.withTransaction {
            val name = semester.name.trim()
            val start = semester.startDate
            if (name.isBlank()) return@withTransaction "请输入学期名称。"
            if (start?.dayOfWeek != DayOfWeek.MONDAY) return@withTransaction "请选择第一周的周一。"
            val existing = semesters.find(semester.id)
            val storedCourses = if (existing == null) emptyList() else courses.readAll(semester.id).map { it.toCourse() }
            if (existing != null && existing.startDateEpochDay == null && storedCourses.isNotEmpty() && !confirmLegacyWeeks) {
                return@withTransaction "请核对旧课表周数，并确认按教学周保留这些数字。"
            }
            val invalid = storedCourses.firstOrNull { it.validationError(semester) != null }
            if (invalid != null) {
                return@withTransaction "「${invalid.name}」超出新学期的教学周或节次范围，请先修改课程。"
            }
            val row = SemesterEntity(
                semester.id, name, start.toEpochDay(), semester.weekCount, semester.periodCount,
                semester.academicTerm, semester.school, selected = false,
            )
            if (existing == null) semesters.insert(row) else semesters.update(row)
            semesters.select(semester.id)
            null
        }

    override suspend fun save(course: ScheduledCourse): SaveCourseResult = database.withTransaction {
        val semester = semesters.find(course.semesterId)?.toConfig() ?: return@withTransaction SaveCourseResult.Missing
        val normalized = course.normalized()
        normalized.validationError(semester)?.let { return@withTransaction SaveCourseResult.Invalid(it) }
        val existing = courses.readAll(semester.id).map { it.toCourse() }
        if (normalized.id != 0L && existing.none { it.id == normalized.id }) {
            return@withTransaction SaveCourseResult.Missing
        }
        val conflicts = existing.filter { it.id != normalized.id && normalized.conflictsWith(it) }
        if (conflicts.isNotEmpty()) return@withTransaction SaveCourseResult.Conflict(conflicts)
        writeCourse(normalized)
        SaveCourseResult.Saved
    }

    override suspend fun reviewImport(
        target: ImportTarget,
        mode: ImportMode,
        candidates: List<ImportCandidate>,
        academicTerm: String?,
        school: String?,
    ): ImportReview? = database.withTransaction {
        reviewImportInTransaction(target, mode, candidates, academicTerm, school)
    }

    private suspend fun reviewImportInTransaction(
        target: ImportTarget,
        mode: ImportMode,
        candidates: List<ImportCandidate>,
        academicTerm: String?,
        school: String?,
    ): ImportReview? {
        val stored = semesters.find(target.semester.id)?.toConfig()
        if (target.create != (stored == null)) return null
        if (target.restoreSettings && !target.create && mode != ImportMode.Replace) return null
        val config = if (target.restoreSettings) target.semester else stored ?: target.semester
        val startDate = config.startDate
        if (config.name.isBlank() || (startDate == null && !target.restoreSettings) ||
            (startDate != null && startDate.dayOfWeek != DayOfWeek.MONDAY)) return null
        val associated = config.copy(
            academicTerm = config.academicTerm ?: academicTerm,
            school = config.school ?: school,
        )
        val existing = if (stored != null) courses.readAll(config.id).map { it.toCourse() } else emptyList()
        return planCourseImport(
            target.copy(semester = associated), mode, candidates, existing, academicTerm, school, stored,
        )
    }

    override suspend fun commitImport(review: ImportReview): ImportCommitResult = database.withTransaction {
        val verified = reviewImportInTransaction(
            review.target, review.mode, review.candidates, review.academicTerm, review.school,
        )
        if (verified != review || !review.canCommit) return@withTransaction ImportCommitResult.ReviewChanged
        val config = review.target.semester
        val current = semesters.find(config.id)
        if (current == null || review.target.restoreSettings) {
            val restored = SemesterEntity(
                config.id, config.name, config.startDate?.toEpochDay(), config.weekCount, config.periodCount,
                config.academicTerm, config.school, selected = current?.selected ?: false,
            )
            if (current == null) semesters.insert(restored) else semesters.update(restored)
        } else if (current.academicTerm != config.academicTerm || current.school != config.school) {
            semesters.update(current.copy(academicTerm = config.academicTerm, school = config.school))
        }
        if (review.mode == ImportMode.Replace) courses.deleteAll(config.id)
        val imported = review.accepted.map { it.course }
        if (imported.isNotEmpty()) {
            val ids = courses.insertAll(imported.map(ScheduledCourse::toEntity))
            check(ids.size == imported.size)
            courses.insertWeeks(imported.zip(ids).flatMap { (course, id) -> course.toWeekEntities(id) })
        }
        semesters.select(config.id)
        ImportCommitResult.Applied(config, review.accepted.size)
    }

    private suspend fun writeCourse(course: ScheduledCourse) {
        val entity = course.toEntity()
        val id = if (entity.id == 0L) courses.insert(entity) else {
            check(courses.update(entity) == 1)
            courses.deleteWeeks(entity.id)
            entity.id
        }
        courses.insertWeeks(course.toWeekEntities(id))
    }

    override suspend fun delete(semesterId: String, courseId: Long): Boolean = courses.delete(semesterId, courseId) > 0
}

private fun ScheduledCourse.toEntity() = CourseEntity(
    id, semesterId, name, teacher, location, day, startPeriod, endPeriod, color, building, classroom, sourceWarnings,
)

private fun ScheduledCourse.toWeekEntities(courseId: Long) = weekRanges.mapIndexed { index, week ->
    CourseWeekEntity(courseId, index, week.startWeek, week.endWeek, week.pattern)
}
