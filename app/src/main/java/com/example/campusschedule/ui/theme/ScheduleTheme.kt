package com.example.campusschedule.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.example.campusschedule.data.CourseColor

private val ScheduleColors = lightColorScheme(
    primary = Color(0xFF2455CC),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE2EAFF),
    onPrimaryContainer = Color(0xFF173B91),
    background = Color(0xFFF7F9FD),
    onBackground = Color(0xFF17233A),
    surface = Color.White,
    onSurface = Color(0xFF17233A),
    onSurfaceVariant = Color(0xFF4F5D75),
    outline = Color(0xFF74829B),
    outlineVariant = Color(0xFFDDE4F0),
)

private val ScheduleDarkColors = darkColorScheme(
    primary = Color(0xFFAEC6FF),
    onPrimary = Color(0xFF062C72),
    primaryContainer = Color(0xFF234275),
    onPrimaryContainer = Color(0xFFDBE6FF),
    secondaryContainer = Color(0xFF354360),
    onSecondaryContainer = Color(0xFFE0E7FB),
    background = Color(0xFF101722),
    onBackground = Color(0xFFE1E9F8),
    surface = Color(0xFF182234),
    onSurface = Color(0xFFE1E9F8),
    onSurfaceVariant = Color(0xFFB8C6DC),
    outline = Color(0xFF899CB9),
    outlineVariant = Color(0xFF354560),
)

@Composable
fun ScheduleTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) ScheduleDarkColors else ScheduleColors, content = content)
}

@Composable
internal fun CourseColor.coursePalette(): Pair<Color, Color> {
    if (isSystemInDarkTheme()) return when (this) {
        CourseColor.Blue -> Color(0xFF263F6A) to Color(0xFFDCE7FF)
        CourseColor.Green -> Color(0xFF18483B) to Color(0xFFC5F5E6)
        CourseColor.Violet -> Color(0xFF443662) to Color(0xFFEDE0FF)
        CourseColor.Amber -> Color(0xFF4F3D1C) to Color(0xFFFFE6B1)
        CourseColor.Pink -> Color(0xFF572E4A) to Color(0xFFFFDAEE)
    }
    return lightCoursePalette()
}

private fun CourseColor.lightCoursePalette(): Pair<Color, Color> = when (this) {
    CourseColor.Blue -> Color(0xFFDBE6FF) to Color(0xFF1E459B)
    CourseColor.Green -> Color(0xFFD9F3EB) to Color(0xFF195C4D)
    CourseColor.Violet -> Color(0xFFE9E1FC) to Color(0xFF533583)
    CourseColor.Amber -> Color(0xFFFBECD4) to Color(0xFF6C4816)
    CourseColor.Pink -> Color(0xFFF9DFEC) to Color(0xFF78294F)
}
