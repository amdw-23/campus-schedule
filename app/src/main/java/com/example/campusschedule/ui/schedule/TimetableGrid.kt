package com.example.campusschedule.ui.schedule

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.campusschedule.data.ScheduledCourse
import com.example.campusschedule.ui.theme.coursePalette
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val ShortDate: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d", Locale.CHINA)

@Composable
internal fun WeekTimetable(
    monday: LocalDate,
    today: LocalDate,
    courses: List<ScheduledCourse>,
    periodCount: Int,
    modifier: Modifier,
    onOpenDay: (LocalDate) -> Unit,
    onOpenCourse: (ScheduledCourse) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val gutter = (maxWidth * 0.09f).coerceIn(27.dp, 43.dp)
        val dayWidth = (maxWidth - gutter) / 7
        val wide = dayWidth >= 65.dp
        val grouped = remember(courses) { courses.groupBy { it.day } }

        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                PeriodHeading(gutter, Modifier.width(gutter).fillMaxHeight())
                DayOfWeek.entries.forEach { day ->
                    val date = monday.with(day)
                    WeekDayHeading(
                        date, date == today, dayWidth, Modifier.weight(1f), onOpenDay = { onOpenDay(date) },
                    )
                }
            }
            HorizontalDivider()
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val periodHeight = fittedPeriodHeight(maxHeight, periodCount, 29.dp, if (wide) 66.dp else 52.dp)
                Row(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Column(Modifier.width(gutter).background(MaterialTheme.colorScheme.background)) {
                        repeat(periodCount) { index ->
                            PeriodNumber(index + 1, Modifier.fillMaxWidth().height(periodHeight))
                        }
                    }
                    DayOfWeek.entries.forEach { day ->
                        val date = monday.with(day)
                        Box(Modifier.weight(1f).height(periodHeight * periodCount)) {
                            WeekDayGrid(periodCount, periodHeight, date == today, day.value >= 6)
                            grouped[day].orEmpty().forEach { course ->
                                key(course.id) {
                                    val cardHeight = periodHeight * (course.endPeriod - course.startPeriod + 1)
                                    val shortSingle = course.endPeriod == course.startPeriod && cardHeight < 40.dp
                                    WeekCourseCard(
                                        course, cardHeight, wide, shortSingle,
                                        Modifier.fillMaxWidth()
                                            .offset(y = periodHeight * (course.startPeriod - 1))
                                            .height(cardHeight)
                                            .padding(
                                                horizontal = if (wide) 3.dp else 1.5.dp,
                                                vertical = if (shortSingle) 0.5.dp else 1.5.dp,
                                            ),
                                        onClick = { onOpenCourse(course) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WeekDayHeading(
    date: LocalDate,
    isToday: Boolean,
    width: Dp,
    modifier: Modifier,
    onOpenDay: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dayLabel = DayLabels[date.dayOfWeek.ordinal]
    val formattedDate = date.format(ShortDate)
    val density = LocalDensity.current
    val fitsFullDay = width >= with(density) { 12.sp.toDp() * 2 } + 3.dp
    val fitsDate = width >= with(density) { 11.sp.toDp() * 2.8f } + 3.dp
    Column(
        modifier.padding(horizontal = 1.dp)
            .clip(RoundedCornerShape(topStart = 7.dp, topEnd = 7.dp))
            .background(if (isToday) colors.primaryContainer else colors.surface)
            .semantics {
                if (isToday) stateDescription = "今天"
                if (!fitsFullDay || !fitsDate) contentDescription = "$dayLabel $formattedDate"
            }
            .clickable(role = Role.Button, onClickLabel = "查看当天课表", onClick = onOpenDay)
            .heightIn(min = 38.dp).padding(vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val color = if (isToday) colors.onPrimaryContainer else colors.onSurface
        Text(
            if (fitsFullDay) dayLabel else dayLabel.takeLast(1),
            color = color, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        if (fitsDate) Text(formattedDate, color = color, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1)
    }
}

@Composable
private fun WeekDayGrid(periodCount: Int, periodHeight: Dp, isToday: Boolean, weekend: Boolean) {
    val colors = MaterialTheme.colorScheme
    val background = when {
        isToday -> colors.primaryContainer.copy(alpha = 0.30f)
        weekend -> colors.background
        else -> colors.surface
    }
    Column(Modifier.fillMaxSize().padding(start = 1.dp).background(background)) {
        repeat(periodCount) {
            Box(Modifier.fillMaxWidth().height(periodHeight)) {
                HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = colors.outlineVariant.copy(alpha = 0.68f))
            }
        }
    }
}

@Composable
private fun WeekCourseCard(
    course: ScheduledCourse,
    height: Dp,
    wide: Boolean,
    shortSingle: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val (background, foreground) = course.color.coursePalette()
    val lineHeight = when {
        shortSingle -> 13.sp
        wide -> 17.sp
        else -> 15.sp
    }
    val lineHeightDp = with(LocalDensity.current) { lineHeight.toDp() }
    val textHeight = height - if (shortSingle) 2.dp else 9.dp
    val lineBudget = (textHeight / lineHeightDp).toInt().coerceAtLeast(1)
    val showLocation = wide && lineBudget >= 4 && course.displayLocation != null
    Card(
        onClick = onClick, modifier = modifier, shape = RoundedCornerShape(if (wide) 9.dp else 6.dp),
        colors = CardDefaults.cardColors(containerColor = background, contentColor = foreground),
    ) {
        Column(
            Modifier.fillMaxSize().padding(
                horizontal = if (wide) 5.dp else 2.dp,
                vertical = if (shortSingle) 0.5.dp else 3.dp,
            ),
        ) {
            Text(
                course.name,
                fontSize = if (wide) 13.sp else 12.sp,
                lineHeight = lineHeight,
                letterSpacing = 0.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = if (showLocation) minOf(lineBudget - 1, 3) else minOf(lineBudget, 4),
                overflow = TextOverflow.Ellipsis,
            )
            if (showLocation) {
                Text(course.displayLocation.orEmpty(), fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun DayTimetable(
    date: LocalDate,
    courses: List<ScheduledCourse>,
    periodCount: Int,
    modifier: Modifier,
    onOpenCourse: (ScheduledCourse) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val gutter = (maxWidth * 0.12f).coerceIn(34.dp, 54.dp)
        val scheduled = remember(courses) { courses.associateBy { it.startPeriod } }

        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                PeriodHeading(gutter, Modifier.width(gutter).fillMaxHeight())
                Box(Modifier.weight(1f).background(MaterialTheme.colorScheme.primaryContainer)
                    .heightIn(min = 36.dp).padding(horizontal = 12.dp, vertical = 5.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        if (courses.isEmpty()) "${DayLabels[date.dayOfWeek.ordinal]}暂无课程" else "${courses.size} 门课程",
                        color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            HorizontalDivider()
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val periodHeight = fittedPeriodHeight(maxHeight, periodCount, 30.dp, 58.dp)
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    var period = 1
                    while (period <= periodCount) {
                        val course = scheduled[period]
                        val first = period
                        val last = course?.endPeriod ?: first
                        val slotHeight = periodHeight * (last - first + 1)
                        if (course == null) {
                            Box(Modifier.fillMaxWidth().height(slotHeight)) {
                                PeriodNumber(first, Modifier.width(gutter).fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.background))
                                HorizontalDivider(Modifier.align(Alignment.BottomCenter))
                            }
                        } else {
                            key(course.id) {
                                DayCourseRow(first..last, gutter, slotHeight, course) { onOpenCourse(course) }
                            }
                        }
                        period = last + 1
                    }
                }
            }
        }
    }
}

@Composable
private fun DayCourseRow(
    periods: IntRange,
    gutter: Dp,
    slotHeight: Dp,
    course: ScheduledCourse,
    onClick: () -> Unit,
) {
    val (background, foreground) = course.color.coursePalette()
    Row(Modifier.fillMaxWidth().heightIn(min = slotHeight).height(IntrinsicSize.Min)) {
        Column(Modifier.width(gutter).fillMaxHeight().background(MaterialTheme.colorScheme.background)) {
            periods.forEach { period -> PeriodNumber(period, Modifier.fillMaxWidth().weight(1f)) }
        }
        Card(
            onClick = onClick,
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 2.dp).fillMaxHeight(),
            shape = RoundedCornerShape(9.dp),
            colors = CardDefaults.cardColors(containerColor = background, contentColor = foreground),
        ) {
            Column(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(course.name, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
                val metadata = listOfNotNull(
                    course.periodLabel,
                    course.teacher?.takeIf { it.isNotBlank() }?.let { "教师 $it" },
                    course.displayLocation?.let { "地点 $it" },
                )
                Text(metadata.joinToString(" · "), fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
    }
}

@Composable
private fun PeriodHeading(width: Dp, modifier: Modifier) {
    val fits = width >= with(LocalDensity.current) { 11.sp.toDp() * 2 } + 2.dp
    Box(
        modifier.background(MaterialTheme.colorScheme.background).semantics {
            if (!fits) contentDescription = "节次"
        },
        contentAlignment = Alignment.Center,
    ) {
        Text(if (fits) "节次" else "节", fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun PeriodNumber(period: Int, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Text("$period", fontSize = 12.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun fittedPeriodHeight(available: Dp, periodCount: Int, minimum: Dp, maximum: Dp): Dp =
    with(LocalDensity.current) {
        val fitPx = available.roundToPx() / periodCount
        val readablePx = (minimum * fontScale.coerceAtLeast(1f)).roundToPx()
        fitPx.coerceAtLeast(readablePx).coerceAtMost(maximum.roundToPx().coerceAtLeast(readablePx)).toDp()
    }
