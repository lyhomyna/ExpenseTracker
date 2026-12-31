package dev.local.expenses

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object TrackerMotion {
    const val feedback = 150
    const val selection = 200
}

internal object TrackerShapes {
    val row = RoundedCornerShape(8.dp)
    val key = RoundedCornerShape(12.dp)
    val badge = RoundedCornerShape(16.dp)
    val card = RoundedCornerShape(24.dp)
    val material = Shapes(small = key, medium = badge, large = card, extraLarge = card)
}

internal object TrackerType {
    val title = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
    val total = title.copy(fontSize = 30.sp, lineHeight = 36.sp)
    val amount = title.copy(fontSize = 17.sp, lineHeight = 22.sp)
    val field = title.copy(fontWeight = FontWeight.Medium)
    val number = TextStyle(fontSize = 22.sp, lineHeight = 28.sp)
    val secondary = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
    val axis = 11.sp
    val material = Typography(headlineSmall = title, headlineMedium = total,
        bodySmall = secondary, labelSmall = caption)
}

internal object TrackerColors {
    val categories = listOf(0xff68b081,0xff6499d2,0xffea995d,0xff9684d9,
        0xffdb80a6,0xffcc736c,0xff58ada4,0xffbc9952).map { Color(it) }
    val light = lightColorScheme(
        primary = Color(0xff6952aa), primaryContainer = Color(0xffe5dfff),
        surface = Color.White, onSurface = Color(0xff1c1929),
        surfaceContainer = Color(0xfff3f2f7), tertiaryContainer = Color(0xffe1f5e9))
    val dark = darkColorScheme(
        primary = Color(0xffc9bcff), primaryContainer = Color(0xff393549),
        surface = Color(0xff17171d), onSurface = Color(0xfffaf9ff),
        surfaceContainer = Color(0xff292731), tertiaryContainer = Color(0xff203b31))
    val delete = Color(0xffb72c48)
    val medianDark = Color(0xffffb586)
    val medianLight = Color(0xffa44112)
}

@Composable
internal fun TrackerTheme(dark: Boolean, content: @Composable () -> Unit) {
    val palette = if (dark) TrackerColors.dark else TrackerColors.light
    MaterialTheme(colorScheme = palette, typography = TrackerType.material,
        shapes = TrackerShapes.material, content = content)
}

@Composable
internal fun selectedFill(selected: Boolean): Color {
    val surface = MaterialTheme.colorScheme.surface
    return animateColorAsState(if (selected) surface else surface.copy(alpha = 0f),
        tween(TrackerMotion.feedback), label = "Period tab").value
}


