package dk.skaermro.ui.tema

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Inspireret af Nover: en næsten sort baggrund, gråtoner, kort med en tynd
 * kant og grønt, når noget er beskyttet. Knapperne er hvide. Appen er altid
 * mørk, også når telefonen ikke er.
 */

private val Nover = darkColorScheme(
    primary = Color(0xFFF2F2F4),
    onPrimary = Color(0xFF111114),
    primaryContainer = Color(0xFF26262C),
    onPrimaryContainer = Color(0xFFF2F2F4),
    inversePrimary = Color(0xFF3A3A42),
    secondary = Color(0xFFB4B4BC),
    onSecondary = Color(0xFF111114),
    secondaryContainer = Color(0xFF26262C),
    onSecondaryContainer = Color(0xFFE6E6EA),
    tertiary = Color(0xFFF5B451),
    onTertiary = Color(0xFF2A1A00),
    tertiaryContainer = Color(0xFF3A2C12),
    onTertiaryContainer = Color(0xFFFFD89A),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2A0000),
    errorContainer = Color(0xFF3B1717),
    onErrorContainer = Color(0xFFFFB4B4),
    background = Color(0xFF0E0E11),
    onBackground = Color(0xFFF2F2F4),
    surface = Color(0xFF0E0E11),
    onSurface = Color(0xFFF2F2F4),
    surfaceVariant = Color(0xFF26262C),
    onSurfaceVariant = Color(0xFFA1A1AA),
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFFF2F2F4),
    inverseOnSurface = Color(0xFF111114),
    surfaceBright = Color(0xFF17171B),
    surfaceDim = Color(0xFF0E0E11),
    surfaceContainerLowest = Color(0xFF0A0A0C),
    surfaceContainerLow = Color(0xFF131316),
    surfaceContainer = Color(0xFF18181C),
    surfaceContainerHigh = Color(0xFF202025),
    surfaceContainerHighest = Color(0xFF2A2A30),
    outline = Color(0xFF52525B),
    outlineVariant = Color(0xFF2C2C33),
    scrim = Color.Black,
)

private val standard = Typography()

private val Typografi = Typography(
    displaySmall = standard.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-1).sp),
    headlineLarge = standard.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.75).sp),
    headlineMedium = standard.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineSmall = standard.headlineSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.25).sp),
    titleLarge = standard.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = standard.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp),
    titleSmall = standard.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    bodyLarge = standard.bodyLarge.copy(letterSpacing = 0.15.sp),
    labelLarge = standard.labelLarge.copy(fontWeight = FontWeight.SemiBold),
)

private val Former = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

object Farver {
    /** Beskyttet, som ringen om knappen i Nover. */
    val god = Color(0xFF5EE39A)
    val godFlade = Color(0xFF13291D)
    val advarsel = Color(0xFFF5B451)

    /** Farverne til apps i skærmtids-ringen. Lyse nok til at ses på den mørke baggrund. */
    val apps = listOf(
        Color(0xFF2DD4BF),
        Color(0xFFFB923C),
        Color(0xFF818CF8),
        Color(0xFFF472B6),
        Color(0xFFA3E635),
        Color(0xFFD6B98C),
    )
}

/** Tal med lige brede tegn, som tælleren i Nover: "00:24:13", "1 t 24 min". */
val Tal: FontFamily = FontFamily.Monospace

/** Appens tema: altid mørkt, i Novers gråtoner. */
@Composable
fun SkaermroTema(indhold: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Nover, typography = Typografi, shapes = Former, content = indhold)
}
