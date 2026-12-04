package dk.skaermro.ui.tema

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Inspireret af Material 3 Expressive (Android 16): baggrunden er let tonet,
 * og indholdet ligger på hvide flader (surfaceBright) uden kanter, samlet i
 * grupper med store runde hjørner.
 */

private val Lys = lightColorScheme(
    primary = Color(0xFF00696F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF9DF0F6),
    onPrimaryContainer = Color(0xFF002022),
    inversePrimary = Color(0xFF80D4DA),
    secondary = Color(0xFF4A6365),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCE8E9),
    onSecondaryContainer = Color(0xFF051F21),
    tertiary = Color(0xFF9A4524),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDBCF),
    onTertiaryContainer = Color(0xFF380D00),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFEFF4F4),
    onBackground = Color(0xFF161D1D),
    surface = Color(0xFFEFF4F4),
    onSurface = Color(0xFF161D1D),
    surfaceVariant = Color(0xFFDAE4E5),
    onSurfaceVariant = Color(0xFF3F4949),
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFD5DBDB),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF5F9F9),
    surfaceContainer = Color(0xFFE9EFEF),
    surfaceContainerHigh = Color(0xFFE3E9E9),
    surfaceContainerHighest = Color(0xFFDDE4E4),
    outline = Color(0xFF6F7979),
    outlineVariant = Color(0xFFBEC8C9),
)

private val Moerk = darkColorScheme(
    primary = Color(0xFF80D4DA),
    onPrimary = Color(0xFF00363A),
    primaryContainer = Color(0xFF004F54),
    onPrimaryContainer = Color(0xFF9DF0F6),
    inversePrimary = Color(0xFF00696F),
    secondary = Color(0xFFB1CBCD),
    onSecondary = Color(0xFF1C3436),
    secondaryContainer = Color(0xFF324B4D),
    onSecondaryContainer = Color(0xFFCCE8E9),
    tertiary = Color(0xFFFFB59A),
    onTertiary = Color(0xFF5B1A00),
    tertiaryContainer = Color(0xFF7B2E10),
    onTertiaryContainer = Color(0xFFFFDBCF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0B1213),
    onBackground = Color(0xFFDDE4E4),
    surface = Color(0xFF0B1213),
    onSurface = Color(0xFFDDE4E4),
    surfaceVariant = Color(0xFF3F4949),
    onSurfaceVariant = Color(0xFFBEC8C9),
    surfaceBright = Color(0xFF1B2324),
    surfaceDim = Color(0xFF0B1213),
    surfaceContainerLowest = Color(0xFF070D0E),
    surfaceContainerLow = Color(0xFF141B1C),
    surfaceContainer = Color(0xFF182020),
    surfaceContainerHigh = Color(0xFF222A2B),
    surfaceContainerHighest = Color(0xFF2D3536),
    outline = Color(0xFF889393),
    outlineVariant = Color(0xFF3F4949),
)

private val standard = Typography()

private val Typografi = Typography(
    displaySmall = standard.displaySmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    headlineLarge = standard.headlineLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    headlineMedium = standard.headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp),
    headlineSmall = standard.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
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
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

object Farver {
    val god = Color(0xFF2E7D32)
    val godLys = Color(0xFFC8E6C9)
    val advarsel = Color(0xFFC77700)

    /** Farverne til apps i skærmtids-ringen. */
    val apps = listOf(
        Color(0xFF00838F),
        Color(0xFFE8710A),
        Color(0xFF5E6AD2),
        Color(0xFFD33F8C),
        Color(0xFF7CB342),
        Color(0xFF8D6E63),
    )
}

/** Farver fra baggrundsbilledet findes fra Android 12. */
val kanDynamiskeFarver: Boolean get() = Build.VERSION.SDK_INT >= 31

/** Om appen bruger farver fra baggrundsbilledet, og hvordan det ændres. */
data class Farvevalg(val dynamisk: Boolean, val saet: (Boolean) -> Unit)

val LocalFarvevalg = staticCompositionLocalOf<Farvevalg?> { null }

/**
 * Appens tema. Med [dynamisk] (Material You) kommer farverne fra telefonens
 * baggrundsbillede, ligesom i Googles egne apps. Fladerne lægges så, at
 * indholdet stadig står på lyse kort over en let tonet baggrund.
 */
@Composable
fun SkaermroTema(moerk: Boolean = isSystemInDarkTheme(), dynamisk: Boolean = false, indhold: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val farver = when {
        dynamisk && kanDynamiskeFarver && moerk -> dynamiskMoerk(ctx)
        dynamisk && kanDynamiskeFarver -> dynamiskLys(ctx)
        moerk -> Moerk
        else -> Lys
    }
    MaterialTheme(colorScheme = farver, typography = Typografi, shapes = Former, content = indhold)
}

@RequiresApi(31)
private fun dynamiskLys(ctx: Context): ColorScheme {
    val d = dynamicLightColorScheme(ctx)
    return d.copy(
        background = d.surfaceContainer,
        surface = d.surfaceContainer,
        surfaceBright = d.surfaceContainerLowest,
        surfaceContainerLow = d.surfaceContainerLow,
    )
}

@RequiresApi(31)
private fun dynamiskMoerk(ctx: Context): ColorScheme {
    val d = dynamicDarkColorScheme(ctx)
    return d.copy(
        background = d.surfaceContainerLowest,
        surface = d.surfaceContainerLowest,
        surfaceBright = d.surfaceContainer,
        surfaceContainerLow = d.surfaceContainerLow,
    )
}
