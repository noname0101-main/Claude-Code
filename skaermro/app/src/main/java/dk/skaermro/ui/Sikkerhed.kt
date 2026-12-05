package dk.skaermro.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.MoreTime
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QuestionAnswer
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dk.skaermro.logik.BUTIK_AABEN_MINUTTER
import dk.skaermro.logik.JA
import dk.skaermro.logik.Kategori
import dk.skaermro.logik.NEJ
import dk.skaermro.logik.Spoergsmaal
import dk.skaermro.logik.aabnButik
import dk.skaermro.logik.dansk
import dk.skaermro.logik.givLov
import dk.skaermro.logik.klokken
import dk.skaermro.logik.klokkenTekst
import dk.skaermro.logik.lukButik
import dk.skaermro.logik.medEkstraTid
import dk.skaermro.logik.medGodkendelse
import dk.skaermro.logik.sidenTekst
import dk.skaermro.logik.spaerApp
import dk.skaermro.logik.varighed
import dk.skaermro.model.AppInfo
import dk.skaermro.model.Haendelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Regler
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle

/*
 * Forældrenes side af sikkerheden: det, der venter på svar, og indstillingerne
 * for nye apps, app-butikker, skoletid og kategorier.
 */

fun kategoriIkon(k: Kategori): ImageVector = when (k) {
    Kategori.SPIL -> Icons.Rounded.SportsEsports
    Kategori.SOCIALE -> Icons.Rounded.Forum
    Kategori.VIDEO -> Icons.Rounded.OndemandVideo
    Kategori.BROWSER -> Icons.Rounded.Public
    Kategori.KAMERA -> Icons.Rounded.CameraAlt
}

/** "man–fre", "man, ons og fre", "hver dag" */
fun dageTekst(dage: List<Int>): String {
    val d = dage.filter { it in 1..7 }.distinct().sorted()
    fun navn(n: Int) = DayOfWeek.of(n).getDisplayName(TextStyle.SHORT, dansk).trimEnd('.')
    return when {
        d.isEmpty() -> "ingen dage"
        d.size == 7 -> "hver dag"
        d.size >= 3 && d.last() - d.first() == d.size - 1 -> "${navn(d.first())}–${navn(d.last())}"
        d.size == 1 -> navn(d.first())
        else -> d.dropLast(1).joinToString(", ") { navn(it) } + " og " + navn(d.last())
    }
}

fun skoletidTekst(r: Regler): String =
    if (r.skoletidFra != null && r.skoletidTil != null) {
        "${klokkenTekst(r.skoletidFra)}–${klokkenTekst(r.skoletidTil)} ${dageTekst(r.skoledage)}"
    } else {
        "Slået fra"
    }

/** Ét spørgsmål under "Venter på dig" med knapperne til at svare. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpoergsmaalKort(
    s: Spoergsmaal,
    barnNavn: String,
    apps: List<AppInfo>,
    r: Regler,
    nuMs: Long,
    onSvar: (List<Haendelse>, String, Regler?) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val idag = Instant.ofEpochMilli(nuMs).atZone(zone).toLocalDate()
    fun appNavn(p: String?) = apps.firstOrNull { it.pakke == p }?.navn ?: p ?: "appen"
    Kort {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val pakke = when (s) {
                    is Spoergsmaal.NyApp -> s.pakke
                    is Spoergsmaal.Anmodet -> s.haendelse.pakke?.takeIf { s.haendelse.type != HaendelsesType.BUTIK }
                }
                if (pakke != null) {
                    AppLogo(pakke, appNavn(pakke), stoerrelse = 44.dp)
                } else {
                    val ikon = when ((s as Spoergsmaal.Anmodet).haendelse.type) {
                        HaendelsesType.BUTIK -> Icons.Rounded.Storefront
                        HaendelsesType.ANMODNING -> Icons.Rounded.MoreTime
                        else -> Icons.Rounded.QuestionAnswer
                    }
                    IkonCirkel(ikon, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, 44.dp)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    when (s) {
                        is Spoergsmaal.NyApp -> {
                            Text(appNavn(s.pakke), style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (s.anmodninger.isNotEmpty()) "Ny app. $barnNavn beder om lov til at bruge den." else "Ny app. Den kan først bruges, når I siger ja.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        is Spoergsmaal.Anmodet -> {
                            Text(s.haendelse.tekst, style = MaterialTheme.typography.titleMedium)
                            Text(sidenTekst(s.haendelse.tid, nuMs), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (s) {
                    is Spoergsmaal.NyApp -> {
                        OutlinedButton(onClick = { onSvar(s.anmodninger, NEJ, r.spaerApp(s.pakke)) }) { Text("Spær") }
                        Button(onClick = { onSvar(s.anmodninger, JA, r.givLov(s.pakke)) }) { Text("Tillad") }
                    }
                    is Spoergsmaal.Anmodet -> {
                        OutlinedButton(onClick = { onSvar(s.anmodninger, NEJ, null) }) { Text("Nej") }
                        val h = s.haendelse
                        when (h.type) {
                            HaendelsesType.ANMODNING -> listOf(15, 30).forEach { m ->
                                Button(onClick = { onSvar(s.anmodninger, JA, r.medEkstraTid(m, idag)) }) { Text("+${varighed(m)}") }
                            }
                            HaendelsesType.BUTIK -> Button(onClick = { onSvar(s.anmodninger, JA, r.aabnButik(nuMs)) }) {
                                Text("Åbn i $BUTIK_AABEN_MINUTTER min")
                            }
                            else -> {
                                val p = h.pakke
                                Button(onClick = { onSvar(s.anmodninger, JA, p?.let { r.givLov(it) }) }, enabled = p != null) { Text("Tillad") }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Kontakterne under "Sikkerhed" på barnets side. */
@Composable
fun SikkerhedGruppe(r: Regler, nuMs: Long, onRegler: (Regler) -> Unit, onSkoletid: () -> Unit, onKategorier: () -> Unit) {
    val zone = ZoneId.systemDefault()
    Gruppe {
        Raekke(
            "Nye apps skal godkendes",
            undertekst = if (r.nyeAppsFra != null) "Nye apps kan først åbnes, når I siger ja" else "Slået fra",
            ikon = Icons.Rounded.NewReleases,
            onClick = { onRegler(r.medGodkendelse(r.nyeAppsFra == null, nuMs)) },
        ) {
            Switch(checked = r.nyeAppsFra != null, onCheckedChange = { onRegler(r.medGodkendelse(it, nuMs)) }, modifier = Modifier.padding(start = 8.dp))
        }
        val aabenTil = r.butikAabenTil?.takeIf { r.butikLaast && it > nuMs }
        Raekke(
            "App-butikker kræver lov",
            undertekst = when {
                !r.butikLaast -> "Slået fra"
                aabenTil != null -> "Åben til kl. ${klokkenTekst(Instant.ofEpochMilli(aabenTil).atZone(zone).toLocalTime())}"
                else -> "Play Butik, andre butikker og installation af apps er låst"
            },
            ikon = Icons.Rounded.Storefront,
            onClick = { onRegler(r.copy(butikLaast = !r.butikLaast, butikAabenTil = null)) },
            under = if (r.butikLaast) {
                {
                    Row(Modifier.padding(top = 8.dp)) {
                        if (aabenTil != null) {
                            LilleTonalKnap("Luk igen", onClick = { onRegler(r.lukButik()) })
                        } else {
                            LilleTonalKnap("Åbn i $BUTIK_AABEN_MINUTTER min", onClick = { onRegler(r.aabnButik(nuMs)) })
                        }
                    }
                }
            } else null,
        ) {
            Switch(
                checked = r.butikLaast,
                onCheckedChange = { onRegler(r.copy(butikLaast = it, butikAabenTil = null)) },
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        Raekke("Skoletid", undertekst = skoletidTekst(r), ikon = Icons.Rounded.School, pil = true, onClick = onSkoletid)
        Raekke(
            "Spærrede kategorier",
            undertekst = r.spaerredeKategorier.mapNotNull { Kategori.fra(it)?.navn }.joinToString(", ").ifEmpty { "Ingen" },
            ikon = Icons.Rounded.Category,
            pil = true,
            onClick = onKategorier,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SkoletidArk(r: Regler, onGem: (Regler) -> Unit, onLuk: () -> Unit) {
    var start by rememberSaveable { mutableStateOf(klokken(r.skoletidFra) ?: LocalTime.of(8, 0)) }
    var slut by rememberSaveable { mutableStateOf(klokken(r.skoletidTil) ?: LocalTime.of(14, 0)) }
    var dage by rememberSaveable { mutableStateOf(r.skoledage.ifEmpty { listOf(1, 2, 3, 4, 5) }) }
    var vaelger by rememberSaveable { mutableStateOf<Boolean?>(null) } // true = start, false = slut
    Ark(
        "Skoletid",
        onLuk,
        undertekst = "I skoletiden kan barnet kun ringe, skrive SMS og bruge apps, der altid er tilladt (fx en skole-app).",
    ) { luk ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TidFelt("Fra", start, Modifier.weight(1f)) { vaelger = true }
            TidFelt("Til", slut, Modifier.weight(1f)) { vaelger = false }
        }
        Text("Dage", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (1..7).forEach { d ->
                val valgt = d in dage
                FilterChip(
                    selected = valgt,
                    onClick = { dage = if (valgt) dage - d else (dage + d).sorted() },
                    label = { Text(DayOfWeek.of(d).getDisplayName(TextStyle.SHORT, dansk).trimEnd('.').replaceFirstChar { it.uppercase() }) },
                )
            }
        }
        ArkKnapper(
            venstre = if (r.skoletidFra != null) "Slå skoletid fra" else null,
            onVenstre = { onGem(r.copy(skoletidFra = null, skoletidTil = null)); luk() },
            onGem = { onGem(r.copy(skoletidFra = start.toString(), skoletidTil = slut.toString(), skoledage = dage.sorted())); luk() },
            kanGemme = start != slut && dage.isNotEmpty(),
        )
    }
    vaelger?.let { erStart ->
        TidVaelger(
            titel = if (erStart) "Skoletid starter" else "Skoletid slutter",
            tid = if (erStart) start else slut,
            onVaelg = { if (erStart) start = it else slut = it; vaelger = null },
            onLuk = { vaelger = null },
        )
    }
}

@Composable
fun KategoriArk(r: Regler, apps: List<AppInfo>, onGem: (Regler) -> Unit, onLuk: () -> Unit) {
    var valgte by rememberSaveable { mutableStateOf(r.spaerredeKategorier) }
    Ark(
        "Spærrede kategorier",
        onLuk,
        undertekst = "Apps i en spærret kategori kan ikke åbnes. Apps, I har sagt ja til eller givet en tidsgrænse, er undtaget.",
    ) { luk ->
        Gruppe {
            Kategori.entries.forEach { k ->
                val valgt = k.noegle in valgte
                val her = apps.filter { it.kategori == k.noegle }.map { it.navn }
                Raekke(
                    k.navn,
                    undertekst = if (her.isNotEmpty()) "På telefonen: ${her.take(4).joinToString(", ")}${if (her.size > 4) " og ${her.size - 4} mere" else ""}" else k.eksempler,
                    ikon = kategoriIkon(k),
                    ikonFarve = if (valgt) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                    ikonIndhold = if (valgt) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                    onClick = { valgte = if (valgt) valgte - k.noegle else valgte + k.noegle },
                ) {
                    Switch(
                        checked = valgt,
                        onCheckedChange = { valgte = if (it) valgte + k.noegle else valgte - k.noegle },
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
        Text(
            "Skærmro finder kategorien ud fra det, appen selv oplyser, og en liste over kendte apps. Mangler en app, kan I spærre den under Apps.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ArkKnapper(venstre = null, onVenstre = {}, onGem = { onGem(r.copy(spaerredeKategorier = Kategori.entries.map { it.noegle }.filter { it in valgte })); luk() })
    }
}
