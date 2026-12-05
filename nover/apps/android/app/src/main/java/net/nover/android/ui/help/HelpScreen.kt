package net.nover.android.ui.help

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import net.nover.android.AppContainer
import net.nover.android.BuildConfig
import net.nover.android.R
import net.nover.android.core.history.HistoryCodes
import net.nover.android.ui.components.CardDivider
import net.nover.android.ui.components.Gap
import net.nover.android.ui.components.InfoRow
import net.nover.android.ui.components.ListRow
import net.nover.android.ui.components.NoverCard
import net.nover.android.ui.components.NoverIcon
import net.nover.android.ui.components.SectionLabel
import net.nover.android.ui.settings.BodyText
import net.nover.android.ui.settings.SettingsPage
import net.nover.android.ui.settings.openSafely
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens

/** Where help and contact lead; an empty value hides its row. */
data class HelpLinks(val website: String, val supportEmail: String) {
    val privacy: String get() = if (website.isEmpty()) "" else "$website/privatliv"
    val faq: String get() = if (website.isEmpty()) "" else "$website/faq"

    companion object {
        val Build = HelpLinks(BuildConfig.WEBSITE_URL, BuildConfig.SUPPORT_EMAIL)
    }
}

@Composable
fun HelpScreen(c: AppContainer, onBack: () -> Unit, onSecurityCheck: () -> Unit) {
    val context = LocalContext.current
    val links = HelpLinks.Build
    HelpContent(
        links = links,
        version = BuildConfig.VERSION_NAME,
        onBack = onBack,
        onSecurityCheck = onSecurityCheck,
        onOpen = { url -> context.openSafely(Intent(Intent.ACTION_VIEW, url.toUri())) },
        onMail = {
            // Facts that help with a support question; no account data, no IPs.
            val state = c.vpn.state.value
            val body = context.getString(
                R.string.help_mail_body,
                BuildConfig.VERSION_NAME,
                Build.VERSION.RELEASE,
                state.phase.name,
                state.error?.let(HistoryCodes::of) ?: "-",
            )
            val uri = (
                "mailto:" + Uri.encode(links.supportEmail) +
                    "?subject=" + Uri.encode(context.getString(R.string.help_mail_subject)) +
                    "&body=" + Uri.encode(body)
                ).toUri()
            context.openSafely(Intent(Intent.ACTION_SENDTO, uri))
        },
    )
}

@Composable
fun HelpContent(
    links: HelpLinks,
    version: String,
    onBack: () -> Unit,
    onSecurityCheck: () -> Unit,
    onOpen: (String) -> Unit,
    onMail: () -> Unit,
    initiallyOpen: Int = -1,
) {
    SettingsPage(stringResource(R.string.help_title), onBack) {
        Gap(NoverDimens.xs)
        SectionLabel(stringResource(R.string.help_faq))
        val faq = listOf(
            R.string.help_q_protected to R.string.help_a_protected,
            R.string.help_q_not_verified to R.string.help_a_not_verified,
            R.string.help_q_leaks to R.string.help_a_leaks,
            R.string.help_q_private_dns to R.string.help_a_private_dns,
            R.string.help_q_split to R.string.help_a_split,
            R.string.help_q_stored to R.string.help_a_stored,
            R.string.help_q_quick to R.string.help_a_quick,
        )
        NoverCard {
            faq.forEachIndexed { i, (q, a) ->
                if (i > 0) CardDivider()
                FaqItem(stringResource(q), stringResource(a), initiallyOpen = i == initiallyOpen)
            }
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.help_tools))
        NoverCard {
            ListRow(
                title = stringResource(R.string.security_title),
                subtitle = stringResource(R.string.security_row_detail),
                onClick = onSecurityCheck,
                leading = { NoverIcon(R.drawable.ic_shield, null, tint = NoverColors.TextSecondary) },
            )
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.help_contact))
        val rows = buildList<@Composable () -> Unit> {
            if (links.supportEmail.isNotEmpty()) {
                add {
                    LinkRow(R.drawable.ic_mail, stringResource(R.string.help_write_support), links.supportEmail, onMail)
                }
            }
            if (links.website.isNotEmpty()) {
                add { LinkRow(R.drawable.ic_help, stringResource(R.string.help_website_faq), links.faq) { onOpen(links.faq) } }
                add { LinkRow(R.drawable.ic_lock, stringResource(R.string.help_privacy), links.privacy) { onOpen(links.privacy) } }
                add { LinkRow(R.drawable.ic_open_in_new, stringResource(R.string.help_website), links.website) { onOpen(links.website) } }
            }
        }
        if (rows.isEmpty()) {
            BodyText(stringResource(R.string.help_no_contact))
        } else {
            NoverCard {
                rows.forEachIndexed { i, row ->
                    if (i > 0) CardDivider()
                    row()
                }
            }
            Gap(NoverDimens.sm)
            BodyText(stringResource(R.string.help_never_password))
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.settings_about))
        NoverCard { InfoRow(stringResource(R.string.settings_version), version) }
    }
}

@Composable
private fun LinkRow(icon: Int, title: String, detail: String, onClick: () -> Unit) {
    ListRow(
        title = title,
        subtitle = detail.removePrefix("https://"),
        onClick = onClick,
        leading = { NoverIcon(icon, null, tint = NoverColors.TextSecondary) },
    )
}

@Composable
private fun FaqItem(question: String, answer: String, initiallyOpen: Boolean) {
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    val stateText = stringResource(if (open) R.string.help_expanded else R.string.help_collapsed)
    Column(
        Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable(role = Role.Button, onClick = { open = !open })
            .semantics { stateDescription = stateText }
            .padding(horizontal = NoverDimens.md, vertical = NoverDimens.sm),
    ) {
        Row(Modifier.heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(question, style = MaterialTheme.typography.bodyLarge, color = NoverColors.TextPrimary, modifier = Modifier.weight(1f))
            NoverIcon(
                R.drawable.ic_expand_more,
                null,
                tint = NoverColors.TextSecondary,
                modifier = Modifier.rotate(if (open) 180f else 0f),
            )
        }
        if (open) {
            Gap(NoverDimens.xs)
            Text(answer, style = MaterialTheme.typography.bodyMedium, color = NoverColors.TextSecondary)
        }
    }
}
