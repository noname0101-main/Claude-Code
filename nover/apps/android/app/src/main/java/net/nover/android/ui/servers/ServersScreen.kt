package net.nover.android.ui.servers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import net.nover.android.AppContainer
import net.nover.android.R
import net.nover.android.core.api.Server
import net.nover.android.ui.components.CardDivider
import net.nover.android.ui.components.FlagBadge
import net.nover.android.ui.components.LoadingBox
import net.nover.android.ui.components.MessageBanner
import net.nover.android.ui.components.NoverCard
import net.nover.android.ui.components.NoverIcon
import net.nover.android.ui.components.NoverTopBar
import net.nover.android.ui.components.SectionLabel
import net.nover.android.ui.components.ServerMap
import net.nover.android.ui.components.Tone
import net.nover.android.ui.text.errorMessage
import net.nover.android.ui.theme.MonoStyle
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens

@Composable
fun ServersScreen(c: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { ServersViewModel(c) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    ServersContent(
        ui = ui,
        actions = ServersActions(
            onBack = onBack,
            onRefresh = { vm.refresh(forceProbe = true) },
            onRetry = { vm.refresh() },
            onQuery = vm::onQuery,
            onSelect = { s ->
                vm.select(s)
                onBack()
            },
            onFavorite = vm::toggleFavorite,
            onDismissError = vm::dismissError,
        ),
    )
}

/** Everything the server list can ask for; [ServersContent] holds no state of its own. */
data class ServersActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onQuery: (String) -> Unit = {},
    val onSelect: (Server) -> Unit = {},
    val onFavorite: (Server) -> Unit = {},
    val onDismissError: () -> Unit = {},
    /** A map place whose panel starts open (screenshots). */
    val initiallyOpenPlace: String? = null,
)

@Composable
fun ServersContent(ui: ServersUi, actions: ServersActions) {
    val context = LocalContext.current
    val select = actions.onSelect

    Column(Modifier.fillMaxSize()) {
        NoverTopBar(title = stringResource(R.string.servers_title), onBack = actions.onBack, actions = {
            IconButton(onClick = actions.onRefresh, enabled = !ui.loading) {
                NoverIcon(R.drawable.ic_refresh, stringResource(R.string.action_refresh))
            }
        })
        SearchField(ui.query, actions.onQuery)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = NoverDimens.md, end = NoverDimens.md, bottom = NoverDimens.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item {
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                    when {
                        ui.vpnActive -> Hint(stringResource(R.string.servers_latency_vpn_on))
                        ui.probing -> Hint(stringResource(R.string.servers_measuring))
                    }
                    ui.actionError?.let {
                        MessageBanner(errorMessage(context, it), tone = Tone.Error, actionLabel = stringResource(R.string.action_dismiss), onAction = actions.onDismissError)
                    }
                    if (ui.error != null) {
                        MessageBanner(errorMessage(context, ui.error!!), tone = Tone.Error, actionLabel = stringResource(R.string.action_retry), onAction = actions.onRetry)
                    }
                }
            }
            if (!ui.loaded && ui.loading) item { LoadingBox() }

            if (ui.query.isBlank()) {
                if (ui.loaded && ui.groups.isNotEmpty()) {
                    item { Section(stringResource(R.string.map_title)) }
                    item {
                        SectionCard {
                            Column(Modifier.padding(NoverDimens.md)) {
                                Text(
                                    stringResource(R.string.map_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NoverColors.TextSecondary,
                                    modifier = Modifier.padding(bottom = NoverDimens.sm),
                                )
                                ServerMap(
                                    layout = ui.map,
                                    latency = ui.latency,
                                    vpn = ui.vpn,
                                    selectedId = ui.selectedId,
                                    useLabel = stringResource(R.string.action_use),
                                    onUse = select,
                                    initiallyOpen = actions.initiallyOpenPlace,
                                )
                            }
                        }
                    }
                }
                ui.recommended?.let { rec ->
                    item { Section(stringResource(R.string.server_recommended)) }
                    item {
                        SectionCard {
                            ServerRow(rec, ui, showCountry = true, onSelect = select, onFavorite = actions.onFavorite)
                        }
                    }
                }
                if (ui.favorites.isNotEmpty()) {
                    item { Section(stringResource(R.string.servers_favorites)) }
                    item {
                        SectionCard {
                            ui.favorites.forEachIndexed { i, s ->
                                if (i > 0) CardDivider()
                                ServerRow(s, ui, showCountry = true, onSelect = select, onFavorite = actions.onFavorite)
                            }
                        }
                    }
                }
            }
            items(ui.groups, key = { "country-" + it.countryCode }) { group ->
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = NoverDimens.md, bottom = NoverDimens.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(NoverDimens.xs),
                    ) {
                        FlagBadge(group.countryCode, size = 24.dp)
                        SectionLabel(group.country, modifier = Modifier.weight(1f))
                        Text(
                            pluralStringResource(R.plurals.servers_count, group.servers.size, group.servers.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = NoverColors.TextSecondary,
                        )
                    }
                    NoverCard {
                        group.servers.forEachIndexed { i, s ->
                            if (i > 0) CardDivider()
                            ServerRow(s, ui, showCountry = false, onSelect = select, onFavorite = actions.onFavorite)
                        }
                    }
                }
            }
            if (ui.loaded && ui.groups.isEmpty()) {
                item {
                    Text(
                        stringResource(if (ui.query.isBlank()) R.string.servers_empty else R.string.servers_no_match),
                        style = MaterialTheme.typography.bodyMedium,
                        color = NoverColors.TextSecondary,
                        modifier = Modifier.padding(NoverDimens.xl),
                    )
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = NoverColors.TextSecondary, modifier = Modifier.padding(vertical = NoverDimens.xs))
}

@Composable
private fun Section(title: String) {
    Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(top = NoverDimens.md)) { SectionLabel(title) }
}

@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) { NoverCard { content() } }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text(stringResource(R.string.servers_search), color = NoverColors.TextSecondary) },
        leadingIcon = { NoverIcon(R.drawable.ic_search, null, tint = NoverColors.TextSecondary) },
        trailingIcon = if (query.isNotEmpty()) {
            { IconButton(onClick = { onQuery("") }) { NoverIcon(R.drawable.ic_close, stringResource(R.string.action_clear_search), tint = NoverColors.TextSecondary) } }
        } else {
            null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        shape = RoundedCornerShape(NoverDimens.radiusMedium),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = NoverColors.BorderStrong,
            unfocusedBorderColor = NoverColors.Border,
            focusedContainerColor = NoverColors.Surface,
            unfocusedContainerColor = NoverColors.Surface,
            cursorColor = NoverColors.TextPrimary,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NoverDimens.md, vertical = NoverDimens.xs),
    )
}

@Composable
private fun ServerRow(server: Server, ui: ServersUi, showCountry: Boolean, onSelect: (Server) -> Unit, onFavorite: (Server) -> Unit) {
    val selected = ui.selectedId == server.id
    val latency = ui.latency[server.id]
    val status = when (server.status) {
        Server.STATUS_ONLINE -> stringResource(R.string.server_status_online)
        Server.STATUS_MAINTENANCE -> stringResource(R.string.server_status_maintenance)
        else -> stringResource(R.string.server_status_offline)
    }
    val details = buildList {
        add(status)
        server.load?.let { add(stringResource(R.string.server_load, it)) }
        add(server.id)
    }.joinToString(" · ")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .semantics { this.selected = selected }
            .clickable(enabled = server.isOnline, role = Role.Button, onClickLabel = stringResource(R.string.action_select_server)) { onSelect(server) }
            .padding(start = NoverDimens.md, end = NoverDimens.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NoverDimens.sm),
    ) {
        if (showCountry) FlagBadge(server.countryCode, size = 32.dp)
        Column(Modifier.weight(1f).padding(vertical = NoverDimens.sm)) {
            val title = if (showCountry) listOf(server.country, server.city).filter(String::isNotBlank).joinToString(" · ") else server.city
            Text(
                title.ifEmpty { server.id },
                style = MaterialTheme.typography.titleSmall,
                color = if (server.isOnline) NoverColors.TextPrimary else NoverColors.TextSecondary,
            )
            Text(details, style = MaterialTheme.typography.bodySmall, color = NoverColors.TextSecondary)
        }
        Text(
            latency?.let { stringResource(R.string.latency_ms, it) } ?: "—",
            style = MonoStyle,
            color = NoverColors.TextSecondary,
        )
        if (selected) NoverIcon(R.drawable.ic_check, stringResource(R.string.server_selected), tint = NoverColors.Success)
        IconButton(onClick = { onFavorite(server) }) {
            NoverIcon(
                if (server.favorite) R.drawable.ic_star else R.drawable.ic_star_outline,
                stringResource(if (server.favorite) R.string.action_unfavorite else R.string.action_favorite),
                tint = if (server.favorite) NoverColors.TextPrimary else NoverColors.TextSecondary,
            )
        }
    }
}
