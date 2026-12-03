package com.example.campusschedule.ui.schedule

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.campusschedule.data.CourseColor
import com.example.campusschedule.data.CourseWeekRange
import com.example.campusschedule.data.ScheduledCourse
import com.example.campusschedule.data.SemesterConfig
import com.example.campusschedule.data.WeekPattern
import com.example.campusschedule.ui.theme.coursePalette
import java.time.DayOfWeek

@Composable
internal fun CourseEditorScreen(
    course: ScheduledCourse?,
    semester: SemesterConfig,
    initialWeek: Int,
    status: EditStatus,
    onCancel: () -> Unit,
    onFieldChanged: () -> Unit,
    onSave: (ScheduledCourse) -> Unit,
    onDelete: ((Long) -> Unit)?,
    title: String = if (course == null) "添加课程" else "编辑课程",
    requireDaySelection: Boolean = false,
    referenceText: String? = null,
    referenceLabel: String = "原始单元格",
    legacyWeeks: Boolean = semester.startDate == null,
    initialDay: DayOfWeek = DayOfWeek.MONDAY,
) {
    var name by rememberSaveable { mutableStateOf(course?.name.orEmpty()) }
    var teacher by rememberSaveable { mutableStateOf(course?.teacher.orEmpty()) }
    var location by rememberSaveable { mutableStateOf(course?.location.orEmpty()) }
    var building by rememberSaveable { mutableStateOf(course?.building.orEmpty()) }
    var classroom by rememberSaveable { mutableStateOf(course?.classroom.orEmpty()) }
    var day by rememberSaveable {
        mutableStateOf(if (requireDaySelection) null else course?.day ?: initialDay)
    }
    var startPeriod by rememberSaveable { mutableStateOf(if (course == null) "1" else course.startPeriod.takeIf { it > 0 }?.toString().orEmpty()) }
    var endPeriod by rememberSaveable { mutableStateOf(if (course == null) "1" else course.endPeriod.takeIf { it > 0 }?.toString().orEmpty()) }
    var weekInputs by rememberSaveable(stateSaver = WeekInputsSaver) {
        val ranges = course?.weekRanges ?: listOf(CourseWeekRange(initialWeek, initialWeek))
        val inputs = ranges.map { WeekInput(it.startWeek.toString(), it.endWeek.toString(), it.pattern) }
        mutableStateOf(inputs.ifEmpty { listOf(WeekInput("", "", WeekPattern.Every)) })
    }
    var color by rememberSaveable { mutableStateOf(course?.color ?: CourseColor.Blue) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(name, teacher, location, building, classroom, day, startPeriod, endPeriod, weekInputs, color) {
        onFieldChanged()
    }
    BackHandler(onBack = onCancel)
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).imePadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onCancel, enabled = !status.busy) { Text("返回") }
                Text(
                    title,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Button(
                    enabled = !status.busy && day != null,
                    onClick = save@{
                        val selectedDay = day
                        if (selectedDay == null) {
                            return@save
                        }
                        val originalLocation = course?.location
                        val originalRoom = course?.classroom ?: course?.building
                        val editedLocation = if (originalRoom != null && originalRoom == originalLocation &&
                            location == originalLocation
                        ) {
                            classroom.trim().ifEmpty { building.trim() }
                        } else location
                        onSave(
                            ScheduledCourse(
                                id = course?.id ?: 0,
                                semesterId = semester.id,
                                name = name,
                                teacher = teacher,
                                location = editedLocation,
                                day = selectedDay,
                                startPeriod = startPeriod.toIntOrNull() ?: 0,
                                endPeriod = endPeriod.toIntOrNull() ?: 0,
                                weekRanges = weekInputs.map { it.toRange() },
                                color = color,
                                building = building,
                                classroom = classroom,
                                sourceWarnings = course?.sourceWarnings,
                            ),
                        )
                    },
                ) {
                    Text(if (status.busy) "处理中" else "保存")
                }
            }
            HorizontalDivider()
            status.error?.let {
                Text(
                    it,
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                referenceText?.takeIf { it.isNotBlank() }?.let {
                    Text(referenceLabel, style = MaterialTheme.typography.titleSmall)
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("课程名称（必填）") }, singleLine = true, enabled = !status.busy)
                OutlinedTextField(teacher, { teacher = it }, Modifier.fillMaxWidth(), label = { Text("任课教师（选填）") }, singleLine = true, enabled = !status.busy)
                OutlinedTextField(location, { location = it }, Modifier.fillMaxWidth(), label = { Text("上课地点（选填）") }, singleLine = true, enabled = !status.busy)
                OutlinedTextField(building, { building = it }, Modifier.fillMaxWidth(), label = { Text("教学楼（选填）") }, singleLine = true, enabled = !status.busy)
                OutlinedTextField(classroom, { classroom = it }, Modifier.fillMaxWidth(), label = { Text("教室（选填）") }, singleLine = true, enabled = !status.busy)

                Text(if (day == null) "请选择星期（必填）" else "星期", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DayOfWeek.entries.forEach { option ->
                        FilterChip(day == option, { day = option }, { Text(DayLabels[option.ordinal]) }, enabled = !status.busy)
                    }
                }

                Text("节次（1–${semester.periodCount}）", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    NumberField(startPeriod, { startPeriod = it }, "开始节次", !status.busy, Modifier.weight(1f))
                    NumberField(endPeriod, { endPeriod = it }, "结束节次", !status.busy, Modifier.weight(1f))
                }

                val weekType = if (legacyWeeks) "旧课表周数" else "教学周"
                Text("$weekType（1–${semester.weekCount}）", style = MaterialTheme.typography.titleSmall)
                weekInputs.forEachIndexed { index, input ->
                    fun update(value: WeekInput) {
                        weekInputs = weekInputs.mapIndexed { position, current -> if (position == index) value else current }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        NumberField(input.start, { update(input.copy(start = it)) }, "开始周", !status.busy, Modifier.weight(1f))
                        NumberField(input.end, { update(input.copy(end = it)) }, "结束周", !status.busy, Modifier.weight(1f))
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WeekPattern.entries.forEach { option ->
                            FilterChip(input.pattern == option, { update(input.copy(pattern = option)) }, { Text(option.label) }, enabled = !status.busy)
                        }
                        if (weekInputs.size > 1) {
                            TextButton(onClick = { weekInputs = weekInputs.filterIndexed { i, _ -> i != index } }, enabled = !status.busy) {
                                Text("移除周段 ${index + 1}")
                            }
                        }
                    }
                }
                TextButton(
                    onClick = { weekInputs = weekInputs + WeekInput("", "", WeekPattern.Every) },
                    enabled = !status.busy && weekInputs.size < semester.weekCount,
                ) { Text("添加周段") }

                Text("课程颜色", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CourseColor.entries.forEach { option ->
                        val swatch = option.coursePalette().second
                        FilterChip(
                            selected = color == option,
                            onClick = { color = option },
                            label = { Text(option.label) },
                            leadingIcon = { Box(Modifier.size(12.dp).background(swatch, CircleShape)) },
                            enabled = !status.busy,
                        )
                    }
                }

                if (course != null && onDelete != null) {
                    HorizontalDivider()
                    TextButton(onClick = { confirmDelete = true }, enabled = !status.busy) {
                        Text("删除课程", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    if (confirmDelete && course != null && onDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除课程？") },
            text = { Text("「${course.name}」在所有上课周的安排都会一并删除。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete(course.id)
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
}

private data class WeekInput(val start: String, val end: String, val pattern: WeekPattern) {
    fun toRange() = CourseWeekRange(start.toIntOrNull() ?: 0, end.toIntOrNull() ?: 0, pattern)
}

private val WeekInputsSaver = listSaver<List<WeekInput>, String>(
    save = { ranges -> ranges.flatMap { listOf(it.start, it.end, it.pattern.name) } },
    restore = { values -> values.chunked(3).map { WeekInput(it[0], it[1], WeekPattern.valueOf(it[2])) } },
)

@Composable
private fun NumberField(value: String, onChange: (String) -> Unit, label: String, enabled: Boolean, modifier: Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= 2 && it.all { char -> char in '0'..'9' }) onChange(it) },
        modifier = modifier,
        label = { Text(label) },
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

internal val WeekPattern.label: String
    get() = when (this) {
        WeekPattern.Every -> "每周"
        WeekPattern.Odd -> "单周"
        WeekPattern.Even -> "双周"
        WeekPattern.Unknown -> "单双周未标注"
    }

private val CourseColor.label: String
    get() = when (this) {
        CourseColor.Blue -> "蓝色"
        CourseColor.Green -> "绿色"
        CourseColor.Violet -> "紫色"
        CourseColor.Amber -> "暖黄"
        CourseColor.Pink -> "粉色"
    }
