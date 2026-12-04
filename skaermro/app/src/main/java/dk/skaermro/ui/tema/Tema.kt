package dk.skaermro.ui.tema

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Rolige farver: dyb blågrøn, lys grå og en varm koral til advarsler. */
private val Lys = lightColorScheme(
    primary = Color(0xFF1F6F78),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB7ECF2),
    onPrimaryContainer = Color(0xFF001F23),
    secondary = Color(0xFF4A6366),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCE8EB),
    onSecondaryContainer = Color(0xFF051F22),
    tertiary = Color(0xFFB4532F),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDBCF),
    onTertiaryContainer = Color(0xFF3A0B00),
    background = Color(0xFFF5F8F8),
    onBackground = Color(0xFF171D1E),
    surface = Color(0xFFF5F8F8),
    onSurface = Color(0xFF171D1E),
    surfaceVariant = Color(0xFFDAE4E5),
    onSurfaceVariant = Color(0xFF3F484A),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFEFF4F4),
    surfaceContainer = Color(0xFFE9EFEF),
    surfaceContainerHigh = Color(0xFFE3E9E9),
    surfaceContainerHighest = Color(0xFFDEE4E4),
    outline = Color(0xFF6F797A),
    outlineVariant = Color(0xFFBFC8CA),
)

private val Moerk = darkColorScheme(
    primary = Color(0xFF82D3DD),
    onPrimary = Color(0xFF00363C),
    primaryContainer = Color(0xFF004F56),
    onPrimaryContainer = Color(0xFFB7ECF2),
    secondary = Color(0xFFB1CBCE),
    onSecondary = Color(0xFF1C3437),
    secondaryContainer = Color(0xFF324B4E),
    onSecondaryContainer = Color(0xFFCCE8EB),
    tertiary = Color(0xFFFFB59D),
    onTertiary = Color(0xFF5D1900),
    tertiaryContainer = Color(0xFF8A3A1A),
    onTertiaryContainer = Color(0xFFFFDBCF),
    background = Color(0xFF0F1415),
    onBackground = Color(0xFFDEE3E4),
    surface = Color(0xFF0F1415),
    onSurface = Color(0xFFDEE3E4),
    surfaceVariant = Color(0xFF3F484A),
    onSurfaceVariant = Color(0xFFBFC8CA),
    // Kortene bruger "lowest", så her er den lysere end baggrunden.
    surfaceContainerLowest = Color(0xFF1B2122),
    surfaceContainerLow = Color(0xFF171D1E),
    surfaceContainer = Color(0xFF1B2122),
    surfaceContainerHigh = Color(0xFF252B2C),
    surfaceContainerHighest = Color(0xFF303637),
    outline = Color(0xFF899294),
    outlineVariant = Color(0xFF3F484A),
)

object Farver {
    val god = Color(0xFF2E7D32)
    val advarsel = Color(0xFFC77700)
}

@Composable
fun SkaermroTema(moerk: Boolean = isSystemInDarkTheme(), indhold: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (moerk) Moerk else Lys, content = indhold)
}
