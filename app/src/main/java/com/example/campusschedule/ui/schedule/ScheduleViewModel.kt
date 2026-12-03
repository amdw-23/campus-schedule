package com.example.campusschedule.ui.schedule

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.campusschedule.data.SaveCourseResult
import com.example.campusschedule.data.ScheduleRepository
import com.example.campusschedule.data.ScheduledCourse
import com.example.campusschedule.data.SemesterConfig
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ScheduleUiState(
    val date: LocalDate,
    val today: LocalDate,
    val semester: SemesterConfig,
    val semesters: List<SemesterConfig> = emptyList(),
    val allCourses: List<ScheduledCourse> = emptyList(),
    val isLoading: Boolean = true,
    val loadError: Boolean = false,
) {
    val monday: LocalDate get() = date.with(DayOfWeek.MONDAY)
    val weekNumber: Int? get() = semester.weekFor(date)
    val isCurrentWeek: Boolean get() = monday == today.with(DayOfWeek.MONDAY)
    val courses: List<ScheduledCourse>
        get() = weekNumber?.let { week -> allCourses.filter { it.occursIn(week) } }.orEmpty()
}

data class EditStatus(val busy: Boolean = false, val error: String? = null)

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleViewModel(
    private val savedState: SavedStateHandle,
    private val repository: ScheduleRepository,
) : ViewModel() {
    private val today = MutableStateFlow(LocalDate.now())
    private val selectedDate = savedState.getStateFlow<Long?>("selectedDate", savedState.get<Long>("selectedMonday"))
    val initialEditorDay: DayOfWeek
        get() = DayOfWeek.of(savedState.get<Int>("editorDay") ?: DayOfWeek.MONDAY.value)

    val editingId = savedState.getStateFlow<Long?>("editingId", null)
    private val currentEditStatus = MutableStateFlow(EditStatus())
    val editStatus = currentEditStatus.asStateFlow()
    private val currentNotice = MutableStateFlow<String?>(null)
    val notice = currentNotice.asStateFlow()

    private data class CourseLoad(
        val semesters: List<SemesterConfig>,
        val courses: List<ScheduledCourse>,
        val failed: Boolean = false,
    )

    private val courseLoad = repository.observeSemesters()
        .flatMapLatest { semesters ->
            val active = semesters.firstOrNull()
            if (active == null) flowOf(CourseLoad(semesters, emptyList()))
            else repository.observeCourses(active.id).map { CourseLoad(semesters, it) }
        }
        .catch { emit(CourseLoad(emptyList(), emptyList(), failed = true)) }

    val uiState = combine(
        selectedDate,
        today,
        courseLoad,
    ) { epochDay, date, load ->
        val semester = load.semesters.firstOrNull() ?: SemesterConfig.Default
        val selected = epochDay?.let(LocalDate::ofEpochDay) ?: defaultDate(semester, date)
        ScheduleUiState(
            selected, date, semester, load.semesters, load.courses,
            isLoading = false, loadError = load.failed,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        ScheduleUiState(today.value, today.value, SemesterConfig.Default),
    )

    private val currentSemesterStatus = MutableStateFlow(EditStatus())
    val semesterStatus = currentSemesterStatus.asStateFlow()

    fun clearSemesterError() {
        if (!currentSemesterStatus.value.busy) currentSemesterStatus.value = EditStatus()
    }

    fun selectSemester(semester: SemesterConfig) {
        if (currentSemesterStatus.value.busy) return
        viewModelScope.launch {
            try {
                if (repository.selectSemester(semester.id)) showSemester(semester, preserveDate = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentNotice.value = "切换学期失败，请重试。"
            }
        }
    }

    fun saveSemester(semester: SemesterConfig, confirmLegacyWeeks: Boolean, onSaved: () -> Unit) {
        if (currentSemesterStatus.value.busy) return
        currentSemesterStatus.value = EditStatus(busy = true)
        viewModelScope.launch {
            val sameSemester = uiState.value.semester.id == semester.id
            val error = try {
                repository.saveSemester(semester, confirmLegacyWeeks)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "保存学期失败，请重试。"
            }
            currentSemesterStatus.value = EditStatus(error = error)
            if (error == null) {
                showSemester(semester, preserveDate = sameSemester)
                onSaved()
            }
        }
    }

    private fun showSemester(semester: SemesterConfig, preserveDate: Boolean) {
        val selected = uiState.value.date
        val anchor = when {
            preserveDate && semester.weekFor(selected) != null -> selected
            else -> defaultDate(semester, today.value)
        }
        selectDate(anchor)
    }

    private fun defaultDate(semester: SemesterConfig, date: LocalDate): LocalDate =
        if (semester.weekFor(date) == null && semester.startDate != null) semester.startDate else date

    fun showImportedSemester(semester: SemesterConfig, count: Int) {
        showSemester(semester, preserveDate = uiState.value.semester.id == semester.id)
        currentNotice.value = "已导入 $count 条课程安排"
    }

    fun openEditor(id: Long = 0L, initialDay: DayOfWeek = DayOfWeek.MONDAY) {
        currentNotice.value = null
        currentEditStatus.value = EditStatus()
        savedState["editorDay"] = initialDay.value
        savedState["editingId"] = id
    }

    fun closeEditor() {
        if (!currentEditStatus.value.busy) savedState["editingId"] = null
    }

    fun clearEditError() {
        val status = currentEditStatus.value
        if (!status.busy && status.error != null) currentEditStatus.value = EditStatus()
    }

    fun clearNotice() {
        currentNotice.value = null
    }

    fun saveCourse(course: ScheduledCourse) {
        if (editingId.value != course.id || currentEditStatus.value.busy) return
        currentEditStatus.value = EditStatus(busy = true)
        viewModelScope.launch {
            val error = try {
                when (val result = repository.save(course)) {
                    SaveCourseResult.Saved -> {
                        val visibleWeek = uiState.value.weekNumber
                        val visible = visibleWeek != null && course.occursIn(visibleWeek)
                        finishEdit(if (visible) "课程已保存" else "课程已保存，当前查看的这一周没有这门课")
                        null
                    }
                    SaveCourseResult.Missing -> "这门课程已被删除。"
                    is SaveCourseResult.Invalid -> result.message
                    is SaveCourseResult.Conflict -> {
                        val names = result.courses.joinToString("、") { it.name }
                        "与「$names」的上课时间冲突，请调整节次、周数或单双周。"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "保存失败，请重试。"
            }
            currentEditStatus.value = EditStatus(error = error)
        }
    }

    fun deleteCourse(courseId: Long) {
        if (courseId == 0L || editingId.value != courseId || currentEditStatus.value.busy) return
        currentEditStatus.value = EditStatus(busy = true)
        viewModelScope.launch {
            val error = try {
                val removed = repository.delete(uiState.value.semester.id, courseId)
                finishEdit(if (removed) "课程已删除" else "这门课程已被删除")
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "删除失败，请重试。"
            }
            currentEditStatus.value = EditStatus(error = error)
        }
    }

    private fun finishEdit(message: String) {
        savedState["editingId"] = null
        currentNotice.value = message
    }

    fun previousWeek() = selectDate(uiState.value.date.minusWeeks(1))

    fun nextWeek() = selectDate(uiState.value.date.plusWeeks(1))

    fun previousDay() = selectDate(uiState.value.date.minusDays(1))

    fun nextDay() = selectDate(uiState.value.date.plusDays(1))

    fun selectDate(date: LocalDate) {
        savedState["selectedDate"] = date.toEpochDay()
    }

    fun returnToToday() {
        today.value = LocalDate.now()
        selectDate(today.value)
    }

    fun refreshToday() {
        val previousDate = today.value
        val currentDate = LocalDate.now()
        if (previousDate == currentDate) return
        val wasToday = selectedDate.value == previousDate.toEpochDay()
        today.value = currentDate
        if (wasToday) selectDate(currentDate)
    }

    companion object {
        fun factory(repository: ScheduleRepository) = viewModelFactory {
            initializer { ScheduleViewModel(createSavedStateHandle(), repository) }
        }
    }
}
