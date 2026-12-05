package net.nover.android.ui.history

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.nover.android.AppContainer
import net.nover.android.R
import net.nover.android.core.history.HistoryCodes
import net.nover.android.core.history.HistoryEntry
import net.nover.android.core.history.HistoryOutcome
import net.nover.android.core.text.Formatting
import net.nover.android.ui.components.CardDivider
import net.nover.android.ui.components.ConfirmDialog
import net.nover.android.ui.components.FlagBadge
import net.nover.android.ui.components.Gap
import net.nover.android.ui.components.ListRow
import net.nover.android.ui.components.NoverCard
import net.nover.android.ui.components.SecondaryButton
import net.nover.android.ui.components.SectionLabel
import net.nover.android.ui.components.SwitchRow
import net.nover.android.ui.settings.BodyText
import net.nover.android.ui.settings.SettingsPage
import net.nover.android.ui.text.serverLabel
import net.nover.android.ui.text.vpnErrorText
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
fun HistoryScreen(c: AppContainer, onBack: () -> Unit) {
    val keep by c.prefs.keepHistory.collectAsStateWithLifecycle()
    val entries by c.history.entries.collectAsStateWithLifecycle()
    HistoryContent(
        keep = keep,
        entries = entries,
        onBack = onBack,
        onKeep = c.prefs::setKeepHistory,
        onClear = c.history::clear,
    )
}

@Composable
fun HistoryContent(
    keep: Boolean,
    entries: List<HistoryEntry>,
    onBack: () -> Unit,
    onKeep: (Boolean) -> Unit,
    onClear: () -> Unit,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var confirmOff by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    // The app's language (per-app language on Android 13+), not the JVM default.
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    SettingsPage(stringResource(R.string.history_title), onBack) {
        Gap(NoverDimens.xs)
        BodyText(stringResource(R.string.history_explain))
        Gap(NoverDimens.md)
        NoverCard {
            SwitchRow(
                title = stringResource(R.string.history_keep),
                subtitle = stringResource(R.string.history_keep_detail),
                checked = keep,
                onCheckedChange = { on -> if (on) onKeep(true) else if (entries.isEmpty()) onKeep(false) else confirmOff = true },
            )
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.history_recent))
        if (entries.isEmpty()) {
            BodyText(stringResource(if (keep) R.string.history_empty else R.string.history_off))
        } else {
            NoverCard {
                entries.forEachIndexed { i, e ->
                    if (i > 0) CardDivider()
                    HistoryRow(context, e, zone, locale)
                }
            }
            Gap(NoverDimens.md)
            SecondaryButton(stringResource(R.string.history_clear), onClick = { confirmClear = true }, color = NoverColors.Danger)
        }
    }
    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.history_clear_title),
            text = stringResource(R.string.history_clear_text),
            confirmLabel = stringResource(R.string.history_clear),
            onConfirm = {
                confirmClear = false
                onClear()
            },
            onDismiss = { confirmClear = false },
            destructive = true,
        )
    }
    if (confirmOff) {
        ConfirmDialog(
            title = stringResource(R.string.history_off_title),
            text = stringResource(R.string.history_off_text),
            confirmLabel = stringResource(R.string.action_turn_off),
            onConfirm = {
                confirmOff = false
                onKeep(false)
            },
            onDismiss = { confirmOff = false },
            destructive = true,
        )
    }
}

@Composable
private fun HistoryRow(context: Context, e: HistoryEntry, zone: ZoneId, locale: Locale) {
    val server = e.server
    val started = formatWhen(e.startedAt, zone, locale)
    val parts = mutableListOf(started)
    val outcome = when (e.outcome) {
        HistoryOutcome.Ended -> stringResource(R.string.history_protected_for, Formatting.duration(e.protectedMillis ?: 0))
        HistoryOutcome.Cancelled -> stringResource(R.string.history_cancelled)
        HistoryOutcome.Failed -> HistoryCodes.toError(e.error)?.let { stringResource(R.string.history_failed_reason, vpnErrorText(context, it)) }
            ?: stringResource(R.string.history_failed)
    }
    if (e.outcome == HistoryOutcome.Failed && e.protectedAt != null) {
        parts += stringResource(R.string.history_protected_for, Formatting.duration(e.protectedMillis ?: 0))
    }
    val rx = e.rxBytes
    val tx = e.txBytes
    if (e.protectedAt != null && rx != null && tx != null) {
        parts += stringResource(R.string.info_data_value, Formatting.bytes(rx, locale), Formatting.bytes(tx, locale))
    }
    ListRow(
        title = server?.let(::serverLabel) ?: stringResource(R.string.history_no_server),
        subtitle = (parts + outcome).joinToString(" · "),
        titleColor = if (e.outcome == HistoryOutcome.Failed) NoverColors.Danger else NoverColors.TextPrimary,
        role = null,
        leading = server?.countryCode?.takeIf { it.isNotEmpty() }?.let { code -> { FlagBadge(code) } },
    )
}

private fun formatWhen(millis: Long, zone: ZoneId, locale: Locale): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(locale)
        .withZone(zone)
        .format(Instant.ofEpochMilli(millis))
