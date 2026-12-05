package net.nover.android.ui.lock

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.nover.android.AppContainer
import net.nover.android.R
import net.nover.android.ui.components.Gap
import net.nover.android.ui.components.MessageBanner
import net.nover.android.ui.components.NoverIcon
import net.nover.android.ui.components.NoverLogo
import net.nover.android.ui.components.PrimaryButton
import net.nover.android.ui.components.SecondaryButton
import net.nover.android.ui.components.Tone
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens

/** What the lock screen shows. */
enum class LockProblem { None, Cancelled, NoScreenLock }

/** Shown instead of the app while the app lock is closed. */
@Composable
fun LockScreen(c: AppContainer) {
    val context = LocalContext.current
    var problem by rememberSaveable { mutableStateOf(LockProblem.None) }
    val authenticate = rememberDeviceAuthenticator(
        title = stringResource(R.string.lock_prompt_title),
        subtitle = stringResource(R.string.lock_prompt_subtitle),
        onStarted = c.lock::onAuthenticationStarted,
    ) { result ->
        c.lock.onAuthenticationFinished(result == AuthResult.Success)
        problem = when (result) {
            AuthResult.Success -> LockProblem.None
            AuthResult.Cancelled -> LockProblem.Cancelled
            AuthResult.Unavailable -> if (context.deviceSecure()) LockProblem.Cancelled else LockProblem.NoScreenLock
        }
    }
    // Ask right away the first time the lock screen appears.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!asked) {
            asked = true
            authenticate()
        }
    }
    LockContent(
        problem = problem,
        onUnlock = authenticate,
        onTurnOff = {
            // Without a screen lock there is nothing to check against; the
            // lock would only keep the owner out.
            c.prefs.setAppLock(false)
        },
    )
}

@Composable
fun LockContent(problem: LockProblem, onUnlock: () -> Unit, onTurnOff: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(NoverDimens.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Gap(NoverDimens.xxl)
            NoverLogo(height = 24.dp)
            Gap(NoverDimens.xxl)
            NoverIcon(R.drawable.ic_lock, null, tint = NoverColors.TextSecondary)
            Gap(NoverDimens.md)
            Text(
                stringResource(R.string.lock_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Gap(NoverDimens.sm)
            Text(
                stringResource(R.string.lock_text),
                style = MaterialTheme.typography.bodyMedium,
                color = NoverColors.TextSecondary,
                textAlign = TextAlign.Center,
            )
            Gap(NoverDimens.lg)
            when (problem) {
                LockProblem.None -> Unit
                LockProblem.Cancelled -> {
                    MessageBanner(stringResource(R.string.lock_cancelled))
                    Gap(NoverDimens.md)
                }
                LockProblem.NoScreenLock -> {
                    MessageBanner(stringResource(R.string.lock_no_screen_lock), tone = Tone.Error)
                    Gap(NoverDimens.md)
                }
            }
            if (problem == LockProblem.NoScreenLock) {
                SecondaryButton(stringResource(R.string.lock_turn_off), onClick = onTurnOff, modifier = Modifier.fillMaxWidth())
            } else {
                PrimaryButton(stringResource(R.string.lock_unlock), onClick = onUnlock)
            }
        }
    }
}
