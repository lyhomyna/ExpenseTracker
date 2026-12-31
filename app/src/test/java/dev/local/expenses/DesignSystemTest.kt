package dev.local.expenses

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignSystemTest {
    @Test fun spacingAndTouchTargets() {
        val grid = listOf(Spacing.xs, Spacing.sm, Spacing.md, Spacing.lg, Spacing.xl, Spacing.xxl)
        assertTrue(grid.zipWithNext().all { (a,b) -> a < b })
        assertTrue(grid.all { it.value % 4f == 0f })
        assertTrue(TrackerSize.touch.value >= 48f)
        assertTrue(TrackerSize.row >= TrackerSize.touch)
    }

    private fun readable(a:Color,b:Color) {
        val x=a.luminance()+0.05f
        val y=b.luminance()+0.05f
        assertTrue("Insufficient contrast for $a on $b",maxOf(x,y)/minOf(x,y)>=4.5f)
    }

    @Test fun themeContrast() {
        for(palette in listOf(TrackerColors.light, TrackerColors.dark)) {
            readable(palette.onSurface,palette.surface)
            readable(palette.onSurface,palette.surfaceContainer)
            readable(palette.onSurface,palette.tertiaryContainer)
            readable(palette.onSurface,palette.primaryContainer)
            readable(palette.primary,palette.primaryContainer)
            readable(palette.onPrimary,palette.primary)
        }
        TrackerColors.categories.forEach { readable(Color.Black,it) }
        readable(Color.White,TrackerColors.delete)
    }
}
