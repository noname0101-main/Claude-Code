package dk.skaermro.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Et ark, der glider op nedefra, som i Googles egne apps.
 * [indhold] får en funktion, der lukker arket pænt.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Ark(
    titel: String?,
    onLuk: () -> Unit,
    undertekst: String? = null,
    indhold: @Composable ColumnScope.(luk: () -> Unit) -> Unit,
) {
    val tilstand = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val luk: () -> Unit = {
        scope.launch { tilstand.hide() }.invokeOnCompletion { if (!tilstand.isVisible) onLuk() }
    }
    ModalBottomSheet(
        onDismissRequest = onLuk,
        sheetState = tilstand,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (titel != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(titel, style = MaterialTheme.typography.headlineSmall)
                    if (undertekst != null) {
                        Text(undertekst, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            indhold(luk)
        }
    }
}
