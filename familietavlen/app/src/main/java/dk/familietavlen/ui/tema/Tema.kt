package dk.familietavlen.ui.tema

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Varme, rolige farver: skovgrøn, creme og terrakotta. */
private val Lys = lightColorScheme(
    primary = Color(0xFF2E6A4F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB4F1CF),
    onPrimaryContainer = Color(0xFF002113),
    secondary = Color(0xFF4D6357),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFE9D9),
    onSecondaryContainer = Color(0xFF0A1F15),
    tertiary = Color(0xFFA14F2B),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDBCC),
    onTertiaryContainer = Color(0xFF370E00),
    background = Color(0xFFFFF8F1),
    onBackground = Color(0xFF1F1B16),
    surface = Color(0xFFFFF8F1),
    onSurface = Color(0xFF1F1B16),
    surfaceVariant = Color(0xFFEFE0D0),
    onSurfaceVariant = Color(0xFF4F453A),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFCF2E8),
    surfaceContainer = Color(0xFFF7EDE2),
    surfaceContainerHigh = Color(0xFFF1E7DC),
    surfaceContainerHighest = Color(0xFFEBE1D7),
    outline = Color(0xFF817567),
    outlineVariant = Color(0xFFD3C4B4),
)

private val Moerk = darkColorScheme(
    primary = Color(0xFF98D5B4),
    onPrimary = Color(0xFF003822),
    primaryContainer = Color(0xFF0F5139),
    onPrimaryContainer = Color(0xFFB4F1CF),
    secondary = Color(0xFFB4CCBD),
    onSecondary = Color(0xFF20352A),
    secondaryContainer = Color(0xFF364B3F),
    onSecondaryContainer = Color(0xFFCFE9D9),
    tertiary = Color(0xFFFFB596),
    onTertiary = Color(0xFF591D02),
    tertiaryContainer = Color(0xFF803818),
    onTertiaryContainer = Color(0xFFFFDBCC),
    background = Color(0xFF17130E),
    onBackground = Color(0xFFECE0D5),
    surface = Color(0xFF17130E),
    onSurface = Color(0xFFECE0D5),
    surfaceVariant = Color(0xFF4F453A),
    onSurfaceVariant = Color(0xFFD3C4B4),
    // Kortene bruger "lowest", så her er den lysere end baggrunden.
    surfaceContainerLowest = Color(0xFF26211B),
    surfaceContainerLow = Color(0xFF1F1B16),
    surfaceContainer = Color(0xFF241F1A),
    surfaceContainerHigh = Color(0xFF2E2924),
    surfaceContainerHighest = Color(0xFF39342E),
    outline = Color(0xFF9C8E80),
    outlineVariant = Color(0xFF4F453A),
)

object Farver {
    /** Farver, man kan give familiemedlemmerne. Medlem.farve er en plads i listen. */
    val medlemsfarver = listOf(
        Color(0xFFEF9A9A), // rød
        Color(0xFFFFCC80), // orange
        Color(0xFFFFF59D), // gul
        Color(0xFFA5D6A7), // grøn
        Color(0xFF90CAF9), // blå
        Color(0xFFCE93D8), // lilla
        Color(0xFFF48FB1), // pink
        Color(0xFF80CBC4), // turkis
    )

    fun medlem(indeks: Int): Color = medlemsfarver[indeks.mod(medlemsfarver.size)]

    /** Farven til point og stjerner. */
    val guld = Color(0xFFF2A900)
}

@Composable
fun FamilietavlenTema(moerk: Boolean = isSystemInDarkTheme(), indhold: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (moerk) Moerk else Lys, content = indhold)
}
