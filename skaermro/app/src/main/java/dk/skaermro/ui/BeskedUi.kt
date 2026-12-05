package dk.skaermro.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect

/** Kan forælderens telefon vise beskeder fra børnene, og må Skærmro køre i baggrunden? */
data class BeskedStatus(val notifikationer: Boolean = true, val batteriFri: Boolean = true) {
    companion object {
        fun af(ctx: Context) = BeskedStatus(
            notifikationer = NotificationManagerCompat.from(ctx).areNotificationsEnabled(),
            batteriFri = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName),
        )
    }
}

/** [BeskedStatus], læst igen hver gang forælderen kommer tilbage til appen (fx fra telefonens indstillinger). */
@Composable
fun rememberBeskedStatus(): BeskedStatus {
    val ctx = LocalContext.current
    var status by remember { mutableStateOf(BeskedStatus.af(ctx)) }
    LifecycleResumeEffect(Unit) {
        status = BeskedStatus.af(ctx)
        onPauseOrDispose { }
    }
    return status
}

/** Hvorfor beskeder fra børnene ikke kommer, eller kan blive forsinket. */
enum class BeskedProblem { NOTIFIKATIONER, BATTERI }

/**
 * Det, forsiden skal advare om. Notifikationer, der er slået fra, nævnes altid;
 * batteriet kun, hvis beskeder skal komme med det samme, og forælderen ikke
 * har sagt "Ikke nu".
 */
fun beskedProblem(status: BeskedStatus, straks: Boolean, batteriAfvist: Boolean): BeskedProblem? = when {
    !status.notifikationer -> BeskedProblem.NOTIFIKATIONER
    straks && !status.batteriFri && !batteriAfvist -> BeskedProblem.BATTERI
    else -> null
}

@Composable
fun BeskedBanner(problem: BeskedProblem, onRet: () -> Unit, onIkkeNu: () -> Unit, modifier: Modifier = Modifier) {
    when (problem) {
        BeskedProblem.NOTIFIKATIONER -> Banner(
            "Du får ikke besked, når børnene beder om mere tid eller om lov til en app.",
            modifier = modifier,
            tone = Tone.FEJL,
            titel = "Notifikationer er slået fra",
            ikon = Icons.Rounded.NotificationsOff,
            handling = "Slå notifikationer til" to onRet,
        )
        BeskedProblem.BATTERI -> Banner(
            "Telefonen kan holde beskeder fra børnene tilbage for at spare strøm.",
            modifier = modifier,
            tone = Tone.ADVARSEL,
            titel = "Beskeder kan blive forsinket",
            ikon = Icons.Rounded.BatteryAlert,
            handling = "Lad Skærmro køre i baggrunden" to onRet,
            onLuk = onIkkeNu,
        )
    }
}

/** Rækkerne under "Beskeder" i Indstillinger. */
@Composable
fun BeskederGruppe(
    straks: Boolean,
    status: BeskedStatus,
    onStraks: (Boolean) -> Unit,
    onNotifikationer: () -> Unit,
    onBatteri: () -> Unit,
) {
    Gruppe {
        Raekke(
            "Beskeder med det samme",
            undertekst = if (straks) {
                "Du får besked, så snart et barn beder om noget. Telefonen holder forbindelsen åben."
            } else {
                "Telefonen kigger efter beskeder ca. hvert kvarter"
            },
            ikon = Icons.Rounded.NotificationsActive,
            onClick = { onStraks(!straks) },
        ) {
            Switch(checked = straks, onCheckedChange = onStraks, modifier = Modifier.padding(start = 8.dp))
        }
        if (!status.notifikationer) {
            Raekke(
                "Notifikationer er slået fra",
                undertekst = "Slå dem til, så du kan få beskeder fra børnene",
                ikon = Icons.Rounded.NotificationsOff,
                ikonFarve = MaterialTheme.colorScheme.errorContainer,
                ikonIndhold = MaterialTheme.colorScheme.onErrorContainer,
                titelFarve = MaterialTheme.colorScheme.error,
                pil = true,
                onClick = onNotifikationer,
            )
        }
        if (straks) {
            Raekke(
                "Kør i baggrunden",
                undertekst = if (status.batteriFri) {
                    "Tilladt. Telefonen holder ikke beskeder tilbage for at spare strøm."
                } else {
                    "Ikke tilladt. Telefonen kan holde beskeder tilbage, når den ikke bruges."
                },
                ikon = if (status.batteriFri) Icons.Rounded.BatteryFull else Icons.Rounded.BatteryAlert,
                pil = !status.batteriFri,
                onClick = if (status.batteriFri) null else onBatteri,
            )
        }
    }
}

/** Telefonens indstillinger for Skærmros notifikationer. */
fun aabnNotifikationsIndstillinger(ctx: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(intent) }
}

/** Spørger, om Skærmro må køre i baggrunden uden batterioptimering. */
fun bedOmBaggrund(ctx: Context) {
    try {
        ctx.startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${ctx.packageName}".toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: ActivityNotFoundException) {
        runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
