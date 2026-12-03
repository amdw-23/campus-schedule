package com.example.campusschedule.ui.schedule

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun ScheduleEmptyState(
    needsSemester: Boolean,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    onImportImage: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val margin = if (maxHeight >= 480.dp) 40.dp else 12.dp
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = margin),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                Modifier.widthIn(max = 440.dp).fillMaxWidth(),
                color = colors.surface,
                contentColor = colors.onSurface,
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, colors.outlineVariant),
            ) {
                Column(
                    Modifier.padding(horizontal = 22.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    SchedulePreviewGlyph()
                    Text(
                        if (needsSemester) "欢迎使用我的课表" else "这个学期还没有课程",
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (needsSemester) "设置第一周日期后，就能按教学周查看课程。也可导入 Excel、图片或 JSON。"
                        else "添加第一门课，或从顶部「导入」使用已有课表。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Button(onClick = onPrimary) {
                        Text(if (needsSemester) "创建第一个学期" else "添加第一门课")
                    }
                    TextButton(onClick = onImportImage) { Text("从图片导入") }
                }
            }
        }
    }
}

@Composable
private fun SchedulePreviewGlyph() {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).background(colors.primaryContainer).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        repeat(3) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(4) { column ->
                    val filled = (row == 0 && column in 0..1) || (row == 1 && column == 2) ||
                        (row == 2 && column >= 2)
                    Box(
                        Modifier.size(8.dp)
                            .background(if (filled) colors.primary else colors.surface, RoundedCornerShape(2.dp)),
                    )
                }
            }
        }
    }
}
