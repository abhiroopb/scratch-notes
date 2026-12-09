package app.scratchnotes.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Dark monochrome palette — dark grey canvas, soft white text.
val Ink = Color(0xFF1C1C1E)
val Panel = Color(0xFF242426)
val Card = Color(0xFF2C2C2E)
val ChipBg = Color(0xFF3A3A3C)
val Paper = Color(0xFFEDEDED)
val Faint = Color(0xFFA0A0A5)
val Line = Color(0xFF3E3E40)

// Accent for schedule pills — the one non-monochrome element.
val Accent = Color(0xFFE5484D)
val OnAccent = Color(0xFFFFFFFF)

private val ColorScheme = darkColorScheme(
    background = Ink,
    onBackground = Paper,
    surface = Panel,
    onSurface = Paper,
    surfaceVariant = Card,
    onSurfaceVariant = Faint,
    surfaceContainer = Card,
    surfaceContainerHigh = ChipBg,
    primary = Paper,
    onPrimary = Ink,
    secondaryContainer = ChipBg,
    onSecondaryContainer = Paper,
    outline = Line,
    outlineVariant = Line,
    error = Color(0xFFCF6679),
    onError = Ink,
)

private val AppTypography = Typography(
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 26.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
)

@Composable
fun ScratchTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ColorScheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}
