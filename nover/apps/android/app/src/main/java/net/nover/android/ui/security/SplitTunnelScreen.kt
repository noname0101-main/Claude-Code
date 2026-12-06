package net.nover.android.ui.security

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.nover.android.AppContainer
import net.nover.android.R
import net.nover.android.core.tunnel.SplitTunnel
import net.nover.android.ui.components.CardDivider
import net.nover.android.ui.components.Gap
import net.nover.android.ui.components.ListRow
import net.nover.android.ui.components.LoadingBox
import net.nover.android.ui.components.MessageBanner
import net.nover.android.ui.components.NoverCard
import net.nover.android.ui.components.NoverTextField
import net.nover.android.ui.components.SecondaryButton
import net.nover.android.ui.components.SectionLabel
import net.nover.android.ui.components.Tone
import net.nover.android.ui.settings.BodyText
import net.nover.android.ui.settings.SettingsPage
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens
import java.text.Collator

/** An app with a launcher icon, which can be let around the VPN. */
data class LaunchableApp(val packageName: String, val label: String, val icon: ImageBitmap? = null)

/** Apps with a launcher icon, NOVER itself left out, sorted by name. Blocking: call on a background thread. */
fun loadLaunchableApps(context: Context): List<LaunchableApp> {
    val pm = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val px = (40 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    val collator = Collator.getInstance()
    return pm.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
        .asSequence()
        .filter { it.activityInfo.packageName != context.packageName && SplitTunnel.isPackageName(it.activityInfo.packageName) }
        .distinctBy { it.activityInfo.packageName }
        .map { info ->
            val app = info.activityInfo.applicationInfo
            val icon = try {
                pm.getApplicationIcon(app).toBitmap(px, px).asImageBitmap()
            } catch (_: RuntimeException) {
                null
            }
            LaunchableApp(info.activityInfo.packageName, pm.getApplicationLabel(app).toString(), icon)
        }
        .sortedWith(compareBy(collator) { it.label })
        .toList()
}

@Composable
fun SplitTunnelScreen(c: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val selected by c.prefs.excludedApps.collectAsStateWithLifecycle()
    val applied by c.vpn.excludedApps.collectAsStateWithLifecycle()
    val vpn by c.vpn.state.collectAsStateWithLifecycle()
    var apps by remember { mutableStateOf<List<LaunchableApp>?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { loadLaunchableApps(context) } }

    SplitTunnelContent(
        ui = SplitTunnelUi(
            apps = apps,
            selected = selected,
            query = query,
            connected = vpn.isBusy,
            pendingChange = vpn.isBusy && applied.toSet() != SplitTunnel.packagesToExclude(selected, context.packageName).toSet(),
        ),
        actions = SplitTunnelActions(
            onBack = onBack,
            onQuery = { query = it },
            onToggle = { pkg, on ->
                val next = if (on) selected + pkg else selected - pkg
                if (next.size <= SplitTunnel.MAX_APPS) c.prefs.setExcludedApps(next)
            },
            onClearAll = { c.prefs.setExcludedApps(emptySet()) },
            onReconnect = {
                val server = c.vpn.state.value.server
                if (server != null && c.vpn.state.value.isBusy) c.vpn.connect(server)
            },
        ),
    )
}

data class SplitTunnelUi(
    /** Null while loading. */
    val apps: List<LaunchableApp>? = null,
    val selected: Set<String> = emptySet(),
    val query: String = "",
    val connected: Boolean = false,
    /** Connected with another selection than the tunnel uses. */
    val pendingChange: Boolean = false,
)

data class SplitTunnelActions(
    val onBack: () -> Unit = {},
    val onQuery: (String) -> Unit = {},
    val onToggle: (String, Boolean) -> Unit = { _, _ -> },
    val onClearAll: () -> Unit = {},
    val onReconnect: () -> Unit = {},
)

@Composable
fun SplitTunnelContent(ui: SplitTunnelUi, actions: SplitTunnelActions) {
    SettingsPage(stringResource(R.string.split_title), actions.onBack) {
        Gap(NoverDimens.xs)
        BodyText(stringResource(R.string.split_explain))
        Gap(NoverDimens.sm)
        MessageBanner(stringResource(R.string.split_warning), tone = Tone.Info)
        Gap(NoverDimens.sm)
        BodyText(stringResource(R.string.split_lockdown_note))
        if (ui.pendingChange) {
            Gap(NoverDimens.md)
            MessageBanner(
                stringResource(R.string.split_reconnect_needed),
                actionLabel = stringResource(R.string.action_reconnect),
                onAction = actions.onReconnect,
            )
        }
        Gap(NoverDimens.lg)
        val count = ui.selected.size
        SectionLabel(
            if (count == 0) stringResource(R.string.split_none_selected) else pluralStringResource(R.plurals.split_bypass_count, count, count),
        )
        if (count > 0) {
            SecondaryButton(stringResource(R.string.split_clear_all), onClick = actions.onClearAll)
            Gap(NoverDimens.sm)
        }
        NoverTextField(
            value = ui.query,
            onValueChange = actions.onQuery,
            label = stringResource(R.string.split_search),
            imeAction = ImeAction.Search,
        )
        Gap(NoverDimens.sm)
        val apps = ui.apps
        if (apps == null) {
            LoadingBox()
            return@SettingsPage
        }
        val q = ui.query.trim()
        val shown = if (q.isEmpty()) apps else apps.filter { it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true) }
        if (shown.isEmpty()) {
            BodyText(stringResource(R.string.split_no_match))
            return@SettingsPage
        }
        // Selected apps first, so the choice is easy to review.
        val ordered = shown.sortedByDescending { it.packageName in ui.selected }
        NoverCard {
            ordered.forEachIndexed { i, app ->
                if (i > 0) CardDivider()
                AppRow(app, checked = app.packageName in ui.selected, onToggle = { actions.onToggle(app.packageName, it) })
            }
        }
    }
}

@Composable
private fun AppRow(app: LaunchableApp, checked: Boolean, onToggle: (Boolean) -> Unit) {
    ListRow(
        title = app.label,
        subtitle = if (checked) stringResource(R.string.split_app_bypasses) else null,
        onClick = { onToggle(!checked) },
        role = Role.Checkbox,
        leading = {
            Box(Modifier.size(32.dp)) {
                app.icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(32.dp)) }
            }
        },
        trailing = {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                colors = CheckboxDefaults.colors(
                    checkedColor = NoverColors.Accent,
                    checkmarkColor = NoverColors.OnAccent,
                    uncheckedColor = NoverColors.TextSecondary,
                ),
            )
        },
    )
}
