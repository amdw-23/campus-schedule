package com.example.campusschedule.ui.schedule

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import com.example.campusschedule.data.ScheduledCourse
import com.example.campusschedule.importing.ImportSource
import com.example.campusschedule.importing.ScheduleImportScreen
import com.example.campusschedule.importing.ScheduleImportViewModel
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val DayLabels = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
private val FullDate = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)

@Composable
internal fun ScheduleRoute(viewModel: ScheduleViewModel, importViewModel: ScheduleImportViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val editingId by viewModel.editingId.collectAsStateWithLifecycle()
    val editStatus by viewModel.editStatus.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val semesterStatus by viewModel.semesterStatus.collectAsStateWithLifecycle()
    val importState by importViewModel.state.collectAsStateWithLifecycle()
    val exportStatus by importViewModel.backupExportStatus.collectAsStateWithLifecycle()
    var importSource by rememberSaveable { mutableStateOf<ImportSource?>(null) }
    var pendingImport by rememberSaveable { mutableStateOf<ImportSource?>(null) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val id = exportId
        exportId = null
        if (uri != null && id != null) importViewModel.exportSemester(context.contentResolver, uri, id)
    }
    var showSemesters by rememberSaveable { mutableStateOf(false) }
    var semesterEditorId by rememberSaveable { mutableStateOf<String?>(null) }
    val stateHolder = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshToday() }
    LaunchedEffect(notice, editingId) {
        val message = notice
        if (message != null && editingId == null) {
            snackbar.showSnackbar(message)
            viewModel.clearNotice()
        }
    }
    LaunchedEffect(exportStatus, importSource, editingId) {
        if (importSource == null && editingId == null && exportStatus != ScheduleImportViewModel.EXPORTING) {
            exportStatus?.let { snackbar.showSnackbar(it); importViewModel.dismissExportStatus() }
        }
    }

    fun openImport(source: ImportSource) {
        if (importState.loadingDraft || importState.busy) return
        if (importState.source != null && importState.source != source && importState.timetable != null) {
            pendingImport = source
        } else importSource = source
    }

    val source = importSource
    if (source != null) {
        ScheduleImportScreen(
            viewModel = importViewModel,
            source = source,
            semesters = state.semesters,
            onClose = { importSource = null },
            onApplied = { semester, count ->
                viewModel.showImportedSemester(semester, count)
                importSource = null
            },
        )
        return
    }

    val id = editingId
    if (id == null) {
        stateHolder.SaveableStateProvider("schedule") {
            ScheduleScreen(
                state = state,
                snackbar = snackbar,
                onPreviousWeek = viewModel::previousWeek,
                onNextWeek = viewModel::nextWeek,
                onPreviousDay = viewModel::previousDay,
                onNextDay = viewModel::nextDay,
                onToday = viewModel::returnToToday,
                onSelectDate = viewModel::selectDate,
                onAdd = { viewModel.openEditor(initialDay = it) },
                onEdit = { viewModel.openEditor(it) },
                onSemesters = { showSemesters = true },
                onImport = ::openImport,
                resumeDraft = importState.source?.takeIf { importState.timetable != null },
                draftNotice = importState.draftNotice?.takeIf { importState.timetable == null },
                exporting = exportStatus == ScheduleImportViewModel.EXPORTING,
                onExport = {
                    if (exportId == null) {
                        exportId = state.semester.id
                        exportPicker.launch("CampusSchedule-${LocalDate.now()}.json")
                    }
                },
                onCreateSemester = {
                    viewModel.clearSemesterError()
                    semesterEditorId = ""
                },
            )
        }
    } else {
        val course = state.allCourses.firstOrNull { it.id == id }
        when {
            (id == 0L && !state.isLoading && !state.loadError) || course != null -> CourseEditorScreen(
                course = course,
                semester = state.semester,
                initialWeek = state.weekNumber ?: 1,
                initialDay = viewModel.initialEditorDay,
                status = editStatus,
                onCancel = viewModel::closeEditor,
                onFieldChanged = viewModel::clearEditError,
                onSave = viewModel::saveCourse,
                onDelete = viewModel::deleteCourse,
            )
            else -> {
                BackHandler(onBack = viewModel::closeEditor)
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        val message = when {
                            state.isLoading -> "正在读取课程…"
                            state.loadError -> "读取课表失败，请重新打开应用后重试。"
                            else -> "找不到这门课程。"
                        }
                        Text(message)
                        TextButton(onClick = viewModel::closeEditor) { Text("返回课表") }
                    }
                }
            }
        }
    }

    pendingImport?.let { next ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text("已有导入草稿") },
            text = { Text("继续上一次编辑，或放弃该草稿后开始新的导入。") },
            confirmButton = {
                TextButton(onClick = { importSource = importState.source; pendingImport = null }) { Text("继续原草稿") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingImport = null
                    importViewModel.discard { importSource = next }
                }) { Text("放弃并继续") }
            },
        )
    }

    if (showSemesters) {
        AlertDialog(
            onDismissRequest = { showSemesters = false },
            title = { Text("学期") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    state.semesters.forEach { semester ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { viewModel.selectSemester(semester); showSemesters = false },
                                modifier = Modifier.weight(1f),
                            ) { Text(semester.name + if (semester.startDate == null) "（待配置）" else "") }
                            TextButton(onClick = {
                                viewModel.clearSemesterError()
                                semesterEditorId = semester.id
                                showSemesters = false
                            }) { Text("设置") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                viewModel.clearSemesterError()
                semesterEditorId = ""
                showSemesters = false
            }) { Text("新建学期") } },
            dismissButton = { TextButton(onClick = { showSemesters = false }) { Text("关闭") } },
        )
    }
    val editingSemester = semesterEditorId
    if (editingSemester != null) {
        val semester = state.semesters.firstOrNull { it.id == editingSemester }
        SemesterSettingsDialog(
            semester = semester,
            hasLegacyCourses = semester != null && semester.startDate == null,
            status = semesterStatus,
            onCancel = { semesterEditorId = null },
            onSave = { config, confirmed ->
                viewModel.saveSemester(config, confirmed) { semesterEditorId = null }
            },
        )
    }
}

@Composable
private fun ScheduleScreen(
    state: ScheduleUiState,
    snackbar: SnackbarHostState,
    onPreviousWeek: () -> Unit,
    onNextWeek: () -> Unit,
    onPreviousDay: () -> Unit,
    onNextDay: () -> Unit,
    onToday: () -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onAdd: (DayOfWeek) -> Unit,
    onEdit: (Long) -> Unit,
    onSemesters: () -> Unit,
    onImport: (ImportSource) -> Unit,
    onCreateSemester: () -> Unit,
    resumeDraft: ImportSource?,
    draftNotice: String?,
    exporting: Boolean,
    onExport: () -> Unit,
) {
    var dayView by rememberSaveable { mutableStateOf(false) }
    val courses = remember(state.allCourses, state.weekNumber) { state.courses }
    var selectedCourseId by rememberSaveable(state.semester.id, state.date.toEpochDay()) { mutableStateOf<Long?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(insets)) {
            val gutter = when {
                maxWidth >= 600.dp -> 20.dp
                maxWidth >= 400.dp -> 12.dp
                else -> 8.dp
            }
            Column(Modifier.fillMaxSize().padding(horizontal = gutter).padding(bottom = 4.dp)) {
                ScheduleToolbar(state, onSemesters, onImport, onExport, exporting)
                if (resumeDraft != null) {
                    TextButton(onClick = { onImport(resumeDraft) }) { Text("继续导入草稿") }
                }
                draftNotice?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (exporting) Text(ScheduleImportViewModel.EXPORTING, style = MaterialTheme.typography.labelLarge)
                if (state.semester.startDate == null) {
                    if (!state.isLoading && !state.loadError && state.semesters.isEmpty()) {
                        ScheduleEmptyState(true, onCreateSemester, Modifier.weight(1f)) { onImport(ImportSource.Image) }
                    } else {
                        PendingSchedule(state, onEdit, Modifier.weight(1f))
                    }
                } else if (state.allCourses.isEmpty() && !state.isLoading && !state.loadError) {
                    ScheduleEmptyState(false, { onAdd(DayOfWeek.MONDAY) }, Modifier.weight(1f)) { onImport(ImportSource.Image) }
                } else {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ViewChip("周视图", !dayView) { dayView = false }
                        ViewChip("日视图", dayView) { dayView = true }
                        FilledTonalButton(
                            onClick = { onAdd(if (dayView) state.date.dayOfWeek else DayOfWeek.MONDAY) },
                            enabled = !state.isLoading && !state.loadError && state.weekNumber != null,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                        ) { Text("添加课程", maxLines = 1) }
                    }
                    DateControls(
                        state,
                        dayView = dayView,
                        onPrevious = if (dayView) onPreviousDay else onPreviousWeek,
                        onNext = if (dayView) onNextDay else onNextWeek,
                        onToday = onToday,
                    )
                    val grid = Modifier.fillMaxWidth().weight(1f)
                        .padding(top = 5.dp)
                        .clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.surface)
                    if (dayView) {
                        DayTimetable(
                            state.date,
                            courses.filter { it.day == state.date.dayOfWeek },
                            state.semester.periodCount, grid,
                            onOpenCourse = { selectedCourseId = it.id },
                        )
                    } else {
                        WeekTimetable(
                            state.monday, state.today, courses, state.semester.periodCount, grid,
                            onOpenDay = { date -> onSelectDate(date); dayView = true },
                            onOpenCourse = { selectedCourseId = it.id },
                        )
                    }
                }
            }
        }
    }

    courses.firstOrNull { it.id == selectedCourseId }?.let { course ->
        CourseDetails(
            course = course,
            date = state.monday.with(course.day),
            onDismiss = { selectedCourseId = null },
            onEdit = {
                selectedCourseId = null
                onEdit(course.id)
            },
        )
    }
}

@Composable
private fun ScheduleToolbar(
    state: ScheduleUiState,
    onSemesters: () -> Unit,
    onImport: (ImportSource) -> Unit,
    onExport: () -> Unit,
    exporting: Boolean,
) {
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val enabled = !state.isLoading && !state.loadError
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(start = 4.dp, end = 3.dp, top = 3.dp, bottom = 3.dp)) {
            Text(
                "我的课表", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                state.semesters.firstOrNull()?.name ?: "教学周课表",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Box {
            TextButton(onClick = { menuOpen = true }, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("导入", maxLines = 1)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("导入 Excel") }, onClick = { menuOpen = false; onImport(ImportSource.Excel) })
                DropdownMenuItem(text = { Text("导入图片") }, onClick = { menuOpen = false; onImport(ImportSource.Image) })
                DropdownMenuItem(text = { Text("导入 JSON") }, onClick = { menuOpen = false; onImport(ImportSource.Json) })
                DropdownMenuItem(text = { Text("恢复学期备份") }, onClick = { menuOpen = false; onImport(ImportSource.Backup) })
                DropdownMenuItem(text = { Text("备份当前学期") }, enabled = state.semesters.isNotEmpty() && !exporting,
                    onClick = { menuOpen = false; onExport() })
            }
        }
        TextButton(onClick = onSemesters, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text("学期设置", maxLines = 1)
        }
    }
}

@Composable
private fun ViewChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected, onClick = onClick,
        label = { Text(label, maxLines = 1) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    )
}

@Composable
private fun DateControls(
    state: ScheduleUiState,
    dayView: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
) {
    val teachingWeek = state.weekNumber?.let { "第${it}周" } ?: "学期范围外"
    val dayLabel = if (state.date == state.today) "今天 · " else ""
    val heading = if (dayView) "$dayLabel${DayLabels[state.date.dayOfWeek.ordinal]}  ${state.date.format(ShortDate)}"
        else teachingWeek
    val subtitle = if (dayView) "${state.date.year}年 · $teachingWeek" else dateRange(state.monday)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f),
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DateArrow(if (dayView) "前一天" else "上一周", "‹", onPrevious)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(heading, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.labelSmall)
            }
            DateArrow(if (dayView) "后一天" else "下一周", "›", onNext)
            TextButton(
                onClick = onToday,
                enabled = if (dayView) state.date != state.today else !state.isCurrentWeek,
                contentPadding = PaddingValues(horizontal = 7.dp),
            ) { Text(if (dayView) "回到今天" else "回到本周", maxLines = 1) }
        }
    }
}

@Composable
private fun DateArrow(label: String, symbol: String, onClick: () -> Unit) {
    IconButton(
        modifier = Modifier.size(48.dp).semantics { contentDescription = label },
        onClick = onClick,
    ) { Text(symbol, style = MaterialTheme.typography.headlineSmall) }
}

@Composable
private fun PendingSchedule(state: ScheduleUiState, onEdit: (Long) -> Unit, modifier: Modifier) {
    val message = when {
        state.isLoading -> "正在读取课表…"
        state.loadError -> "读取课表失败，请重新打开应用后重试。"
        state.semesters.isEmpty() -> "新建学期并设置第一周日期后即可查看教学周。"
        else -> "旧课程已保留。可先点课程修改原周数，再到学期设置确认启用教学周。"
    }
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text(message, Modifier.padding(vertical = 12.dp))
        state.allCourses.forEach { course ->
            Card(
                onClick = { onEdit(course.id) },
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(course.name, style = MaterialTheme.typography.titleSmall)
                    Text("${DayLabels[course.day.ordinal]} · ${course.periodLabel} · 原第 ${course.weeksLabel} 周")
                }
            }
        }
    }
}

@Composable
private fun CourseDetails(
    course: ScheduledCourse,
    date: LocalDate,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(course.name) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("${date.format(FullDate)} · ${DayLabels[date.dayOfWeek.ordinal]}")
                Text(course.periodLabel)
                val location = course.location?.takeIf(String::isNotBlank)
                val building = course.building?.takeIf(String::isNotBlank)
                val classroom = course.classroom?.takeIf(String::isNotBlank)
                if (location != null && location != building && location != classroom) Text("上课地点 $location")
                building?.let { Text("教学楼 $it") }
                classroom?.let { Text("教室 $it") }
                if (course.displayLocation == null) Text("未填写地点")
                Text(course.teacher?.let { "教师 $it" } ?: "未填写教师")
                Text("教学周 ${course.weeksLabel}")
            }
        },
        confirmButton = { TextButton(onClick = onEdit) { Text("编辑课程") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

private fun dateRange(monday: LocalDate): String {
    val sunday = monday.plusDays(6)
    if (monday.year == sunday.year) return "${monday.year} · ${monday.format(ShortDate)}–${sunday.format(ShortDate)}"
    return "${monday.year}/${monday.format(ShortDate)}–${sunday.year}/${sunday.format(ShortDate)}"
}
