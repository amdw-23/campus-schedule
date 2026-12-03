package com.example.campusschedule.importing

import androidx.activity.compose.BackHandler
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.campusschedule.data.ImportMode
import com.example.campusschedule.data.ImportTarget
import com.example.campusschedule.data.SemesterConfig
import com.example.campusschedule.ui.schedule.CourseEditorScreen
import com.example.campusschedule.ui.schedule.DayLabels
import com.example.campusschedule.ui.schedule.EditStatus
import com.example.campusschedule.ui.schedule.SemesterSettingsDialog

@Composable
internal fun ScheduleImportScreen(
    viewModel: ScheduleImportViewModel,
    source: ImportSource,
    semesters: List<SemesterConfig>,
    onClose: () -> Unit,
    onApplied: (SemesterConfig, Int) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val imageImport = source == ImportSource.Image
    val jsonImport = source == ImportSource.Json
    val backupImport = source == ImportSource.Backup
    val structuredPreview = jsonImport || backupImport
    val timetable = state.timetable
    val review = state.review
    val target = state.target
    var pickingSemester by rememberSaveable { mutableStateOf(false) }
    var newSemester by rememberSaveable { mutableStateOf(false) }
    var editingRow by rememberSaveable { mutableStateOf<Int?>(null) }
    var detailsRow by rememberSaveable { mutableStateOf<Int?>(null) }
    var editError by rememberSaveable { mutableStateOf<String?>(null) }
    var confirming by remember(review) { mutableStateOf(false) }
    var discarding by rememberSaveable { mutableStateOf(false) }
    var showOriginal by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.readFile(context.contentResolver, uri, source)
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.readImage(context.contentResolver, uri)
    }

    LaunchedEffect(state.applied) {
        state.applied?.let {
            viewModel.reset()
            onApplied(it.semester, it.count)
        }
    }

    LaunchedEffect(state.error, review) {
        if (state.error != null || review != null) listState.scrollToItem(0)
    }

    val index = editingRow
    val row = index?.let { timetable?.rows?.getOrNull(it) }
    if (index != null && row != null) {
        val semester = target?.semester ?: state.backupSemester ?: SemesterConfig.Default.copy(
            periodCount = timetable?.periodCount ?: SemesterConfig.Default.periodCount,
        )
        key(index) {
            CourseEditorScreen(
                course = row.course,
                semester = semester,
                initialWeek = 1,
                status = EditStatus(error = editError),
                onCancel = { editingRow = null },
                onFieldChanged = { editError = null },
                onSave = { course ->
                    val error = course.validationError(semester)
                    if (error != null) editError = error
                    else {
                        viewModel.updateCourse(index, course)
                        editingRow = null
                    }
                },
                onDelete = null,
                title = "修改识别结果",
                requireDaySelection = row.missingDay,
                referenceText = row.original,
                referenceLabel = when (source) {
                    ImportSource.Image -> "原始识别文字"
                    ImportSource.Json -> "JSON 课表原文"
                    ImportSource.Excel -> "原始单元格"
                    ImportSource.Backup -> "备份课程资料"
                },
                legacyWeeks = false,
            )
        }
        return
    }

    fun close() {
        if (state.busy || state.savingDraft) return
        onClose()
    }
    BackHandler { close() }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).padding(horizontal = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(when (source) {
                    ImportSource.Image -> "导入图片"
                    ImportSource.Json -> "导入 JSON"
                    ImportSource.Excel -> "导入 Excel"
                    ImportSource.Backup -> "恢复学期备份"
                }, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = ::close, enabled = !state.busy && !state.savingDraft) { Text("返回课表") }
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !state.busy && !state.loadingDraft && !state.savingDraft,
                            onClick = {
                                when (source) {
                                    ImportSource.Image -> photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    ImportSource.Json, ImportSource.Backup -> picker.launch(arrayOf(
                                        "application/json", "text/json", "text/plain", "application/octet-stream",
                                    ))
                                    ImportSource.Excel -> picker.launch(arrayOf(
                                        "application/vnd.ms-excel",
                                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                        "application/octet-stream",
                                    ))
                                }
                            },
                        ) { Text(when (source) {
                            ImportSource.Image -> "从相册选图片"
                            ImportSource.Json -> if (timetable == null) "选择 JSON 文件" else "重新选择 JSON 文件"
                            ImportSource.Excel -> "选择 Excel 文件"
                            ImportSource.Backup -> "选择学期备份文件"
                        }) }
                        if (state.busy || state.loadingDraft) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(Modifier.padding(4.dp))
                                Text(when {
                                    state.loadingDraft -> "正在读取本机草稿…"
                                    imageImport && timetable == null -> "正在本机识别图片…"
                                    timetable == null -> "正在读取文件…"
                                    else -> "正在处理…"
                                })
                            }
                        }
                        if (imageImport && state.photo != null) {
                            TextButton(onClick = { showOriginal = true }, enabled = !state.busy) { Text("查看原图") }
                        }
                        if (state.savingDraft) Text("正在保存草稿…", style = MaterialTheme.typography.labelLarge)
                        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        state.draftNotice?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        state.photoMessage?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        if (timetable == null && !state.busy && !state.loadingDraft) {
                            Text(when (source) {
                                ImportSource.Image -> "选择一张保留星期表头和节次列的课表截图（JPG 或 PNG）。"
                                ImportSource.Json -> "选择从浏览器课表提取工具保存的 JSON（版本 1）。"
                                ImportSource.Excel -> "支持河海大学个人课表的 .xls 和同模板 .xlsx。"
                                ImportSource.Backup -> "选择应用生成的整学期备份。请在写入前核对学期设置和课程。"
                            })
                        }
                        if (timetable != null) {
                            Text(
                                if (backupImport) state.backupSemester?.name.orEmpty() else if (imageImport) "识别结果" else
                                    "${timetable.school ?: if (jsonImport) "JSON 课表" else "Excel 课表"} · ${timetable.academicTerm ?: "学年学期未识别"}",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(if (backupImport) "备份有 ${timetable.rows.size} 条课程，已选 ${timetable.rows.count { it.included }} 条。"
                            else "共识别 ${timetable.rows.size} 项，已选 ${timetable.rows.count { it.included }} 项。")
                            state.backupSemester?.let { config ->
                                Text("第一周 ${config.startDate ?: "待配置"} · ${config.weekCount} 周 · 每天 ${config.periodCount} 节")
                                val original = semesters.firstOrNull { it.id == config.id }
                                if (target == null) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(enabled = !state.busy,
                                            onClick = { viewModel.setBackupTarget(null, asCopy = original != null) }) {
                                            Text(if (original == null) "恢复为新学期" else "恢复为独立副本")
                                        }
                                        if (original != null) TextButton(enabled = !state.busy,
                                            onClick = { viewModel.setBackupTarget(original) }) {
                                            Text("恢复到原学期")
                                        }
                                    }
                                    if (original != null) Text("此备份对应已有学期。恢复到原学期需要确认替换。")
                                }
                            }
                            timetable.largestWeek?.let { Text("已选安排的最大周数为第 $it 周。") }
                            if (jsonImport && target == null) {
                                recommendedJsonSemester(timetable.academicTerm, semesters)?.let { recommended ->
                                    TextButton(
                                        onClick = { viewModel.setTarget(ImportTarget(recommended, create = false)) },
                                        enabled = !state.busy,
                                    ) { Text("使用推荐学期 · ${recommended.name}") }
                                }
                            }
                            TextButton(onClick = { pickingSemester = true }, enabled = !state.busy) {
                                val original = target?.let { value -> semesters.firstOrNull { it.id == value.semester.id } }
                                Text(target?.semester?.let { "目标学期 · ${original?.name ?: it.name}" }
                                    ?: if (backupImport) "选择其他目标学期" else "选择或新建目标学期")
                            }
                            val selected = target?.semester
                            if (selected?.academicTerm != null && timetable.academicTerm != null &&
                                selected.academicTerm != timetable.academicTerm
                            ) {
                                Text("文件学期与选中的学期不同，请在提交前核对。", color = MaterialTheme.colorScheme.error)
                            }
                            if (target != null && !backupImport) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        state.mode == ImportMode.Append, { viewModel.setMode(ImportMode.Append) },
                                        { Text("追加") }, enabled = !state.busy,
                                    )
                                    if (!target.create) FilterChip(
                                        state.mode == ImportMode.Replace, { viewModel.setMode(ImportMode.Replace) },
                                        { Text("替换本学期") }, enabled = !state.busy,
                                    )
                                }
                            }
                            if (review != null) {
                                Text("可导入 ${review.accepted.size} 项 · 重复 ${review.duplicates.size} 项 · 待处理 ${review.errors.size} 项")
                            }
                            TextButton(onClick = { discarding = true }, enabled = !state.busy && !state.savingDraft) { Text("放弃草稿") }
                        }
                    }
                }
                if (timetable != null) {
                    val problems = review?.errors.orEmpty().associateBy { it.index }
                    val duplicates = review?.duplicates.orEmpty().associateBy { it.index }
                    itemsIndexed(timetable.rows, key = { i, _ -> i }) { i, draft ->
                        val error = problems[i]?.message ?: draft.issue
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(draft.course.name.ifBlank { "待补充课程" }, style = MaterialTheme.typography.titleMedium)
                                Text(draft.source, style = MaterialTheme.typography.bodySmall)
                                if (structuredPreview) {
                                    JsonCourseSummary(draft)
                                } else if (draft.course.startPeriod > 0) {
                                    Text("${DayLabels[draft.course.day.ordinal]} · ${draft.course.periodLabel} · 周数 ${draft.course.weeksLabel}")
                                }
                                val details = listOfNotNull(draft.course.teacher, draft.course.location)
                                if (!structuredPreview && details.isNotEmpty()) Text(details.joinToString(" · "))
                                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                duplicates[i]?.let { Text(it.message) }
                                if (!draft.included) Text("已跳过")
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (structuredPreview) TextButton(onClick = { detailsRow = i }, enabled = !state.busy) {
                                        Text("查看详情")
                                    }
                                    TextButton(
                                        onClick = { editError = null; editingRow = i },
                                        enabled = !state.busy,
                                    ) { Text("修改") }
                                    TextButton(
                                        onClick = { viewModel.setIncluded(i, !draft.included) },
                                        enabled = !state.busy,
                                    ) { Text(if (draft.included) "跳过" else "包含") }
                                    if (imageImport || jsonImport) {
                                        TextButton(onClick = { viewModel.removeRow(i) }, enabled = !state.busy) {
                                            Text("删除此项")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (!backupImport) item {
                        TextButton(
                            onClick = { viewModel.addRow()?.let { editError = null; editingRow = it } },
                            enabled = !state.busy && timetable.rows.size < MAX_IMPORT_ROWS,
                        ) { Text("手动补充一条") }
                    }
                }
            }
            if (timetable != null) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.End) {
                    if (review?.canCommit == true) {
                        Button(onClick = { confirming = true }, enabled = !state.busy) {
                            Text(if (backupImport) "确认恢复" else "确认导入")
                        }
                    } else {
                        Button(onClick = viewModel::review, enabled = !state.busy && !state.savingDraft) { Text("检查重复与冲突") }
                    }
                }
            }
        }
    }
    if (discarding) AlertDialog(
        onDismissRequest = { discarding = false },
        title = { Text("放弃导入草稿？") },
        text = { Text("本机保存的预览和已做的修改将被清除。") },
        confirmButton = { TextButton(onClick = { discarding = false; viewModel.discard() }) { Text("放弃草稿") } },
        dismissButton = { TextButton(onClick = { discarding = false }) { Text("继续编辑") } },
    )
    if (showOriginal) {
        state.photo?.let { OriginalPhotoDialog(it) { showOriginal = false } }
    }
    detailsRow?.let { index ->
        timetable?.rows?.getOrNull(index)?.let { draft ->
            AlertDialog(
                onDismissRequest = { detailsRow = null },
                title = { Text(draft.course.name.ifBlank { "待补充课程" }) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        JsonCourseSummary(draft)
                        if (draft.original.isNotBlank()) Text(draft.original)
                        if (draft.warnings.isNotEmpty()) Text("原始警告：\n" + draft.warnings.joinToString("\n"))
                        draft.issue?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = { TextButton(onClick = { detailsRow = null }) { Text("关闭详情") } },
            )
        }
    }
    if (pickingSemester && timetable != null) {
        val configured = semesters.filter { backupImport || it.startDate != null }
            .sortedByDescending { timetable.academicTerm != null && it.academicTerm == timetable.academicTerm }
        AlertDialog(
            onDismissRequest = { pickingSemester = false },
            title = { Text("选择目标学期") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (configured.isEmpty()) Text("请先设置目标学期的第一周日期和总教学周数。")
                    configured.forEach { semester ->
                        val matches = timetable.academicTerm != null && semester.academicTerm == timetable.academicTerm
                        TextButton(onClick = {
                            if (backupImport) viewModel.setBackupTarget(semester)
                            else viewModel.setTarget(ImportTarget(semester, create = false))
                            pickingSemester = false
                        }) {
                            Text("${semester.name}${if (matches) "（学年学期匹配）" else ""}")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                pickingSemester = false
                if (backupImport) viewModel.setBackupTarget(null, asCopy = true)
                else newSemester = true
            }) { Text("新建学期") } },
            dismissButton = { TextButton(onClick = { pickingSemester = false }) { Text("取消") } },
        )
    }
    if (newSemester && timetable != null) {
        SemesterSettingsDialog(
            semester = null,
            hasLegacyCourses = false,
            status = EditStatus(),
            onCancel = { newSemester = false },
            onSave = { config, _ ->
                viewModel.setTarget(ImportTarget(config, create = true))
                newSemester = false
            },
            proposedTerm = timetable.academicTerm,
            proposedSchool = timetable.school,
            proposedPeriods = timetable.periodCount,
            requireMonday = jsonImport,
        )
    }
    if (confirming && review != null) {
        val replace = review.mode == ImportMode.Replace
        val description = if (replace) {
            "将删除「${review.originalSemester?.name ?: review.target.semester.name}」现有的 ${review.existingCount} 条课程，再写入 ${review.accepted.size} 条。"
        } else if (backupImport) {
            "将创建「${review.target.semester.name}」，恢复 ${review.accepted.size} 条课程。"
        } else {
            "将向「${review.target.semester.name}」追加 ${review.accepted.size} 条课程，跳过 ${review.duplicates.size} 条重复安排。"
        }
        val targetTerm = review.originalSemester?.academicTerm
        val sourceTerm = review.academicTerm
        val mismatch = targetTerm != null && sourceTerm != null && targetTerm != sourceTerm
        val skipped = timetable?.rows.orEmpty().count { !it.included }
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(if (replace) "确认替换本学期课表？" else if (backupImport) "确认恢复学期？" else "确认追加课程？") },
            text = {
                Text(buildString {
                    append(description)
                    if (backupImport && replace) append("\n同时恢复备份中的学期名称、起始日期、周数和节次设置。")
                    if (replace && skipped > 0) append("\n草稿中有 $skipped 条已跳过的安排。")
                    if (mismatch) append("\n文件学期 $sourceTerm 与目标学期 $targetTerm 不同。")
                })
            },
            confirmButton = { TextButton(onClick = {
                confirming = false
                viewModel.commit()
            }) { Text(if (backupImport) if (replace) "替换并恢复" else "创建并恢复" else if (replace) "替换并导入" else "追加并导入") } },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun JsonCourseSummary(draft: ImportRow) {
    val course = draft.course
    val day = if (draft.missingDay) "星期待核对" else DayLabels[course.day.ordinal]
    val periods = if (course.startPeriod > 0) course.periodLabel else "节次待核对"
    Text("$day · $periods · 教学周 ${course.weeksLabel.ifBlank { "待核对" }}")
    Text("教师：${course.teacher ?: "未提供"}")
    Text("教学楼：${course.building ?: "未提供"} · 教室：${course.classroom ?: "未提供"}")
    draft.warnings.forEach { warning ->
        val label = if (warning == "NO_EXPLICIT_WEEK_PARITY") "单双周未标注" else warning
        Text("源警告：$label", style = MaterialTheme.typography.bodySmall)
    }
}
