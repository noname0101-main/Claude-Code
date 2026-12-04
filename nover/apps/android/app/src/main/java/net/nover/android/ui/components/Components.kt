package net.nover.android.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.nover.android.R
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens
import net.nover.android.ui.theme.STATE_CHANGE_MS
import net.nover.android.ui.text.flagOrNull
import net.nover.android.vpn.VpnNotifications

/** The white NOVER lockup (brand/logo), unaltered. */
@Composable
fun NoverLogo(modifier: Modifier = Modifier, height: Dp = 20.dp) {
    Image(
        painter = painterResource(R.drawable.nover_lockup),
        contentDescription = stringResource(R.string.app_name),
        modifier = modifier.height(height),
    )
}

@Composable
fun NoverIcon(@DrawableRes icon: Int, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = NoverColors.TextPrimary) {
    Icon(painter = painterResource(icon), contentDescription = contentDescription, modifier = modifier.size(22.dp), tint = tint)
}

/** Top bar: back button + title, or custom leading content; actions at the end. 56 dp high. */
@Composable
fun NoverTopBar(
    title: String? = null,
    onBack: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = NoverDimens.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                NoverIcon(R.drawable.ic_back, stringResource(R.string.action_back))
            }
        } else {
            Spacer(Modifier.width(NoverDimens.sm))
        }
        if (leading != null) leading()
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = if (onBack != null) NoverDimens.xxs else 0.dp)
                    .semantics { heading() },
            )
        }
        Spacer(Modifier.weight(1f))
        actions()
    }
}

/** Uppercase section label (tokens: overline). */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = NoverColors.TextSecondary,
        modifier = modifier
            .padding(horizontal = NoverDimens.xxs, vertical = NoverDimens.xs)
            .semantics { heading() },
    )
}

/** Card: #111111 surface, 1 dp #292929 border, 14 dp radius. */
@Composable
fun NoverCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(NoverDimens.radiusLarge))
            .background(NoverColors.Surface)
            .border(1.dp, NoverColors.Border, RoundedCornerShape(NoverDimens.radiusLarge)),
        content = content,
    )
}

@Composable
fun CardDivider() = HorizontalDivider(color = NoverColors.Border, thickness = 1.dp)

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, loading: Boolean = false) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = RoundedCornerShape(NoverDimens.radiusMedium),
        colors = ButtonDefaults.buttonColors(
            containerColor = NoverColors.Accent,
            contentColor = NoverColors.OnAccent,
            disabledContainerColor = NoverColors.Card,
            disabledContentColor = NoverColors.TextSecondary,
        ),
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = NoverColors.TextSecondary)
        } else {
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = NoverColors.TextPrimary) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = NoverDimens.touchTarget),
        shape = RoundedCornerShape(NoverDimens.radiusMedium),
        border = BorderStroke(1.dp, NoverColors.BorderStrong),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color, disabledContentColor = NoverColors.TextTertiary),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = NoverColors.TextSecondary) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = NoverDimens.touchTarget)) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = color)
    }
}

@Composable
fun NoverTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    supporting: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onImeAction: () -> Unit = {},
    password: Boolean = false,
    enabled: Boolean = true,
    singleLine: Boolean = true,
) {
    var visible by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = singleLine,
        isError = error != null,
        supportingText = (error ?: supporting)?.let { { Text(it) } },
        visualTransformation = if (password && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (password) KeyboardType.Password else keyboardType,
            imeAction = imeAction,
            autoCorrectEnabled = false,
        ),
        keyboardActions = KeyboardActions(onAny = { onImeAction() }),
        trailingIcon = if (password) {
            {
                IconButton(onClick = { visible = !visible }) {
                    NoverIcon(
                        if (visible) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                        stringResource(if (visible) R.string.action_hide_password else R.string.action_show_password),
                        tint = NoverColors.TextSecondary,
                    )
                }
            }
        } else {
            null
        },
        shape = RoundedCornerShape(NoverDimens.radiusMedium),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = NoverColors.FocusRing,
            unfocusedBorderColor = NoverColors.Border,
            errorBorderColor = NoverColors.Danger,
            focusedLabelColor = NoverColors.TextPrimary,
            unfocusedLabelColor = NoverColors.TextSecondary,
            cursorColor = NoverColors.TextPrimary,
            focusedContainerColor = NoverColors.Surface,
            unfocusedContainerColor = NoverColors.Surface,
            disabledContainerColor = NoverColors.Surface,
            errorContainerColor = NoverColors.Surface,
            focusedSupportingTextColor = NoverColors.TextSecondary,
            unfocusedSupportingTextColor = NoverColors.TextSecondary,
            errorSupportingTextColor = NoverColors.Danger,
        ),
    )
}

/** A full-width row in a card: title, optional subtitle, trailing content; 56 dp minimum. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    titleColor: Color = NoverColors.TextPrimary,
    onClick: (() -> Unit)? = null,
    role: Role? = Role.Button,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clickable(role = role, onClick = onClick) else Modifier)
            .padding(horizontal = NoverDimens.md, vertical = NoverDimens.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NoverDimens.sm),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = NoverColors.TextSecondary)
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun ChevronRow(title: String, subtitle: String? = null, onClick: () -> Unit, titleColor: Color = NoverColors.TextPrimary) {
    ListRow(title = title, subtitle = subtitle, onClick = onClick, titleColor = titleColor, trailing = {
        NoverIcon(R.drawable.ic_chevron_right, null, tint = NoverColors.TextSecondary)
    })
}

@Composable
fun SwitchRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, subtitle: String? = null, enabled: Boolean = true) {
    ListRow(
        title = title,
        subtitle = subtitle,
        onClick = if (enabled) ({ onCheckedChange(!checked) }) else null,
        role = Role.Switch,
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = NoverColors.OnAccent,
                    checkedTrackColor = NoverColors.Accent,
                    uncheckedThumbColor = NoverColors.TextSecondary,
                    uncheckedTrackColor = NoverColors.Card,
                    uncheckedBorderColor = NoverColors.BorderStrong,
                ),
            )
        },
    )
}

/** Label / value pair inside a card. */
@Composable
fun InfoRow(label: String, value: String, valueColor: Color = NoverColors.TextPrimary, mono: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .padding(horizontal = NoverDimens.md, vertical = NoverDimens.xs)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = NoverColors.TextSecondary, modifier = Modifier.weight(1f))
        Text(
            value,
            style = if (mono) net.nover.android.ui.theme.MonoStyle else MaterialTheme.typography.bodyMedium,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 220.dp),
        )
    }
}

enum class Tone { Info, Error, Success }

/** Inline message with optional action. */
@Composable
fun MessageBanner(
    text: String,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Info,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val accent = when (tone) {
        Tone.Info -> NoverColors.TextSecondary
        Tone.Error -> NoverColors.Danger
        Tone.Success -> NoverColors.Success
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(NoverDimens.radiusMedium))
            .background(NoverColors.Card)
            .border(1.dp, NoverColors.Border, RoundedCornerShape(NoverDimens.radiusMedium))
            .padding(start = NoverDimens.md, end = NoverDimens.xs, top = NoverDimens.xs, bottom = NoverDimens.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
        Spacer(Modifier.width(NoverDimens.sm))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = NoverColors.TextPrimary, modifier = Modifier.weight(1f).padding(vertical = NoverDimens.xs))
        if (actionLabel != null && onAction != null) {
            LinkButton(actionLabel, onAction, color = NoverColors.TextPrimary)
        }
    }
}

/** Coloured dot + state label, colour from tokens.json connectionState. */
@Composable
fun StatusIndicator(phase: VpnPhase, modifier: Modifier = Modifier, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelMedium) {
    val color by animateColorAsState(NoverColors.forPhase(phase), tween(STATE_CHANGE_MS), label = "status")
    val label = stringResource(VpnNotifications.phaseLabel(phase))
    Row(
        modifier = modifier.semantics(mergeDescendants = true) { stateDescription = label },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(NoverDimens.xs))
        Text(label, style = style, color = NoverColors.TextPrimary)
    }
}

/** Country flag (from the API's country code) on a neutral disc; empty disc when unknown. */
@Composable
fun FlagBadge(countryCode: String, modifier: Modifier = Modifier, size: Dp = 36.dp) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(NoverColors.Card)
            .border(1.dp, NoverColors.Border, CircleShape)
            // Decorative: the country name is always next to it.
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        val flag = flagOrNull(countryCode)
        Text(
            text = flag ?: countryCode.take(2).uppercase(),
            fontSize = if (flag != null) (size.value * 0.5f).sp else 11.sp,
            color = NoverColors.TextSecondary,
        )
    }
}

@Composable
fun LoadingBox(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(NoverDimens.xl), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = NoverColors.TextSecondary)
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = { Text(text, style = MaterialTheme.typography.bodyMedium, color = NoverColors.TextSecondary) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmLabel, color = if (destructive) NoverColors.Danger else NoverColors.TextPrimary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = NoverColors.TextSecondary) }
        },
        containerColor = NoverColors.Card,
        shape = RoundedCornerShape(NoverDimens.radiusLarge),
    )
}

/** Vertical spacing helper. */
@Composable
fun Gap(height: Dp) = Spacer(Modifier.height(height))
