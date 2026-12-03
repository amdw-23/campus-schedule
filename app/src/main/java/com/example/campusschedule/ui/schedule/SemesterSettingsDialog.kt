package com.example.campusschedule.ui.schedule

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.campusschedule.data.DEFAULT_PERIOD_COUNT
import com.example.campusschedule.data.MAX_PERIOD_COUNT
import com.example.campusschedule.data.MAX_TEACHING_WEEKS
import com.example.campusschedule.data.SemesterConfig
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

@Composable
internal fun SemesterSettingsDialog(
    semester: SemesterConfig?,
    hasLegacyCourses: Boolean,
    status: EditStatus,
    onCancel: () -> Unit,
    onSave: (SemesterConfig, Boolean) -> Unit,
    proposedTerm: String? = null,
    proposedSchool: String? = null,
    proposedPeriods: Int = DEFAULT_PERIOD_COUNT,
    requireMonday: Boolean = false,
) {
    val id = rememberSaveable { semester?.id ?: UUID.randomUUID().toString() }
    var name by rememberSaveable { mutableStateOf(semester?.name ?: proposedTerm.orEmpty()) }
    var date by rememberSaveable { mutableStateOf(semester?.startDate?.toString().orEmpty()) }
    var weeks by rememberSaveable { mutableStateOf(semester?.weekCount?.toString().orEmpty()) }
    var periods by rememberSaveable { mutableStateOf((semester?.periodCount ?: proposedPeriods).toString()) }
    var legacyConfirmed by rememberSaveable { mutableStateOf(false) }
    var localError by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val parsedDate = parseDate(date)
    val monday = parsedDate?.with(DayOfWeek.MONDAY)

    AlertDialog(
        onDismissRequest = { if (!status.busy) onCancel() },
        title = { Text(if (semester == null) "新建学期" else "学期设置") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(name, { name = it; localError = null }, label = { Text("学期名称") }, singleLine = true, enabled = !status.busy)
                OutlinedTextField(date, { date = it; localError = null }, label = {
                    Text(if (requireMonday) "第一周周一（YYYY-MM-DD）" else "第一周日期（YYYY-MM-DD）")
                }, singleLine = true, enabled = !status.busy)
                TextButton(enabled = !status.busy, onClick = {
                    val initial = parsedDate ?: LocalDate.now()
                    DatePickerDialog(context, { _, year, month, day ->
                        date = LocalDate.of(year, month + 1, day).toString()
                        localError = null
                    }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
                }) { Text("选择第一周日期") }
                if (parsedDate != null && monday != parsedDate) {
                    if (requireMonday) Text("请选择第一周的周一。")
                    else Text("第一周将从 $monday（周一）开始。")
                }
                OutlinedTextField(
                    weeks, { weeks = it; localError = null }, label = { Text("总教学周数") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, enabled = !status.busy,
                )
                OutlinedTextField(
                    periods, { periods = it; localError = null }, label = { Text("每日节次数") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, enabled = !status.busy,
                )
                if (hasLegacyCourses) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(legacyConfirmed, { legacyConfirmed = it; localError = null }, enabled = !status.busy)
                        Text("我已核对旧课程周数，同意将保留的周数用作教学周。")
                    }
                }
                (localError ?: status.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !status.busy, onClick = {
                val count = weeks.toIntOrNull()
                val periodCount = periods.toIntOrNull()
                localError = when {
                    name.isBlank() -> "请输入学期名称。"
                    monday == null -> "请输入有效日期，例如 2026-09-07。"
                    requireMonday && parsedDate != monday -> "请选择第一周的周一。"
                    count == null || count !in 1..MAX_TEACHING_WEEKS -> "教学周数应为 1–$MAX_TEACHING_WEEKS。"
                    periodCount == null || periodCount !in DEFAULT_PERIOD_COUNT..MAX_PERIOD_COUNT ->
                        "每日节次数应为 $DEFAULT_PERIOD_COUNT–$MAX_PERIOD_COUNT。"
                    hasLegacyCourses && !legacyConfirmed -> "请核对旧课程周数后勾选确认。"
                    else -> null
                }
                if (localError == null && monday != null && count != null && periodCount != null) {
                    onSave(
                        SemesterConfig(id, name.trim(), monday, count, periodCount,
                            semester?.academicTerm ?: proposedTerm, semester?.school ?: proposedSchool),
                        legacyConfirmed,
                    )
                }
            }) { Text(if (status.busy) "正在保存" else "保存学期") }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = !status.busy) { Text("取消") } },
    )
}

private fun parseDate(value: String): LocalDate? = try {
    LocalDate.parse(value.trim()).takeIf { it.year in 1..9999 }
} catch (_: DateTimeParseException) {
    null
}
