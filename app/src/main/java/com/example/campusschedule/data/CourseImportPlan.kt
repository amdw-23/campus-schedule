package com.example.campusschedule.data

enum class ImportMode { Append, Replace }

data class ImportTarget(
    val semester: SemesterConfig,
    val create: Boolean,
    val restoreSettings: Boolean = false,
    val allowEmptyBackup: Boolean = false,
)

data class ImportCandidate(val index: Int, val course: ScheduledCourse)

data class ImportProblem(val index: Int, val message: String)

@ConsistentCopyVisibility
data class ImportReview internal constructor(
    val target: ImportTarget,
    val mode: ImportMode,
    val existingCount: Int,
    val accepted: List<ImportCandidate>,
    val duplicates: List<ImportProblem>,
    val errors: List<ImportProblem>,
    internal val existingSnapshot: List<ScheduledCourse>,
    internal val candidates: List<ImportCandidate>,
    internal val originalSemester: SemesterConfig?,
    internal val academicTerm: String?,
    internal val school: String?,
    val unchanged: Boolean = false,
) {
    val canCommit get() = !unchanged && errors.isEmpty() &&
        (accepted.isNotEmpty() || (target.restoreSettings && target.allowEmptyBackup && candidates.isEmpty()))
}

sealed interface ImportCommitResult {
    data class Applied(val semester: SemesterConfig, val count: Int) : ImportCommitResult
    data object ReviewChanged : ImportCommitResult
}

internal fun planCourseImport(
    target: ImportTarget,
    mode: ImportMode,
    candidates: List<ImportCandidate>,
    existing: List<ScheduledCourse>,
    academicTerm: String?,
    school: String?,
    originalSemester: SemesterConfig?,
): ImportReview {
    val semester = target.semester
    val accepted = mutableListOf<ImportCandidate>()
    val errors = mutableListOf<ImportProblem>()
    val duplicates = mutableListOf<ImportProblem>()
    val retained = if (mode == ImportMode.Append) existing.map { ImportCandidate(-1, it.normalized()) } else emptyList()
    val byDay = retained.map(::ImportWindow).groupBy { it.candidate.course.day }
        .mapValuesTo(mutableMapOf()) { (_, values) -> values.toMutableList() }
    for (candidate in candidates) {
        val assigned = candidate.course.copy(id = 0L, semesterId = semester.id)
        val course = if (target.restoreSettings) assigned else assigned.normalized()
        val validation = course.validationError(semester)
        if (validation != null) {
            errors.add(ImportProblem(candidate.index, validation))
            continue
        }
        val item = candidate.copy(course = course)
        val window = ImportWindow(item)
        val day = byDay.getOrPut(course.day, ::mutableListOf)
        val conflicts = day.filter { it.overlaps(window) }.map { it.candidate }
        val different = conflicts.filterNot { course.isDuplicateOf(it.course) }
        if (different.isNotEmpty()) {
            val names = different.map { it.course.name }.distinct().take(4).joinToString("、")
            errors.add(ImportProblem(candidate.index, "与「$names」的上课时间冲突。"))
            continue
        }
        val matching = conflicts.firstOrNull()
        if (matching != null) {
            if (target.restoreSettings) {
                errors.add(ImportProblem(candidate.index, "备份内有重复安排，请核对后跳过其中一条。"))
                continue
            }
            val message = if (matching.index < 0) "与目标课表已有安排重复，将跳过。"
            else "与导入清单中的第 ${matching.index + 1} 项重复，将跳过。"
            duplicates.add(ImportProblem(candidate.index, message))
            continue
        }
        accepted.add(item)
        day.add(window)
    }
    val sameAsExisting = target.restoreSettings && !target.create && originalSemester == semester &&
        errors.isEmpty() && duplicates.isEmpty() && existing.size == accepted.size &&
        existing.groupingBy { it.copy(id = 0) }.eachCount() == accepted.groupingBy { it.course }.eachCount()
    return ImportReview(
        target, mode, existing.size, accepted, duplicates, errors, existing, candidates,
        originalSemester, academicTerm, school, unchanged = sameAsExisting,
    )
}

private class ImportWindow(val candidate: ImportCandidate) {
    private val course = candidate.course
    // At most 53 teaching weeks. A gap or opposite parity has no shared bit.
    private val weeks = (1..MAX_TEACHING_WEEKS).fold(0L) { mask, week ->
        if (course.occursIn(week)) mask or (1L shl (week - 1)) else mask
    }

    fun overlaps(other: ImportWindow): Boolean =
        course.startPeriod <= other.course.endPeriod && other.course.startPeriod <= course.endPeriod &&
            (weeks and other.weeks) != 0L
}
