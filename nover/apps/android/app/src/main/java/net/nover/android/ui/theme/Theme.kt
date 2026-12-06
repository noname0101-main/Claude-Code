package net.nover.android.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.nover.android.core.tunnel.VpnPhase

/** brand/tokens.json → color. */
object NoverColors {
    val Background = Color(0xFF080808)
    val Surface = Color(0xFF111111)
    val Card = Color(0xFF171717)
    val CardHover = Color(0xFF1C1C1C)
    val Border = Color(0xFF292929)
    val BorderStrong = Color(0xFF3A3A3A)
    val TextPrimary = Color(0xFFFFFFFF)

    /** 7:1 on Background, 6:1 on Card: used for all secondary information. */
    val TextSecondary = Color(0xFF999999)

    /** Below 4.5:1 — decorative or disabled only. */
    val TextTertiary = Color(0xFF6B6B6B)
    val Accent = Color(0xFFF2F2F2)
    val AccentPressed = Color(0xFFD6D6D6)
    val OnAccent = Color(0xFF080808)
    val Success = Color(0xFF5BB98C)
    val Warning = Color(0xFFD9A441)
    val Danger = Color(0xFFE5484D)
    val FocusRing = Color(0xFFFFFFFF)

    /** tokens.json → connectionState.*.color */
    fun forPhase(phase: VpnPhase): Color = when (phase) {
        VpnPhase.Disconnected, VpnPhase.Disconnecting -> TextSecondary
        VpnPhase.Connecting, VpnPhase.Reconnecting -> Warning
        VpnPhase.Connected -> Success
        VpnPhase.Error -> Danger
    }
}

/** tokens.json → space / radius. */
object NoverDimens {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 24.dp
    val xl = 32.dp
    val xxl = 48.dp
    val radiusSmall = 6.dp
    val radiusMedium = 10.dp
    val radiusLarge = 14.dp
    val touchTarget = 48.dp
}

/** tokens.json → motion.stateChangeMs */
const val STATE_CHANGE_MS = 150

private val NoverTypography = Typography(
    displayLarge = TextStyle(fontSize = 40.sp, lineHeight = 48.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    displayMedium = TextStyle(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp),
)

/** tokens.json → type.mono */
val MonoStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp)

private val NoverShapes = Shapes(
    extraSmall = RoundedCornerShape(NoverDimens.radiusSmall),
    small = RoundedCornerShape(NoverDimens.radiusSmall),
    medium = RoundedCornerShape(NoverDimens.radiusMedium),
    large = RoundedCornerShape(NoverDimens.radiusLarge),
    extraLarge = RoundedCornerShape(NoverDimens.radiusLarge),
)

private val NoverColorScheme = darkColorScheme(
    primary = NoverColors.Accent,
    onPrimary = NoverColors.OnAccent,
    primaryContainer = NoverColors.Card,
    onPrimaryContainer = NoverColors.TextPrimary,
    secondary = NoverColors.TextSecondary,
    onSecondary = NoverColors.Background,
    secondaryContainer = NoverColors.Card,
    onSecondaryContainer = NoverColors.TextPrimary,
    tertiary = NoverColors.TextSecondary,
    background = NoverColors.Background,
    onBackground = NoverColors.TextPrimary,
    surface = NoverColors.Background,
    onSurface = NoverColors.TextPrimary,
    surfaceVariant = NoverColors.Card,
    onSurfaceVariant = NoverColors.TextSecondary,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = NoverColors.Background,
    surfaceContainerLow = NoverColors.Surface,
    surfaceContainer = NoverColors.Surface,
    surfaceContainerHigh = NoverColors.Card,
    surfaceContainerHighest = NoverColors.CardHover,
    inverseSurface = NoverColors.Accent,
    inverseOnSurface = NoverColors.OnAccent,
    outline = NoverColors.BorderStrong,
    outlineVariant = NoverColors.Border,
    error = NoverColors.Danger,
    onError = NoverColors.TextPrimary,
    scrim = Color(0xCC000000),
)

@Composable
fun NoverTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NoverColorScheme,
        typography = NoverTypography,
        shapes = NoverShapes,
    ) {
        // Screens draw on a plain background, not a Surface, so set the
        // default text and icon colour here; Compose's default is black.
        CompositionLocalProvider(LocalContentColor provides NoverColors.TextPrimary, content = content)
    }
}
