package dk.skaermro.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.ChildCare
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.skaermro.foraelder.SmsVenter
import dk.skaermro.logik.visTelefon

/** De tre måder, en forælder kan logge ind på. */
enum class LoginSide { VALG, EMAIL, TELEFON }

/** Det, login-skærmene kan bede appen om. */
class LoginHandlinger(
    val google: () -> Unit = {},
    val emailLogInd: (email: String, adgangskode: String) -> Unit = { _, _ -> },
    val emailOpret: (navn: String, email: String, adgangskode: String) -> Unit = { _, _, _ -> },
    val glemtAdgangskode: (email: String) -> Unit = {},
    val sendSms: (nummer: String, navn: String) -> Unit = { _, _ -> },
    val bekraeftSms: (kode: String) -> Unit = {},
    val gensendSms: () -> Unit = {},
    val annullerSms: () -> Unit = {},
    val lukFejl: () -> Unit = {},
    val lukBesked: () -> Unit = {},
)

/**
 * Login for forældre: Google, e-mail og adgangskode eller telefonnummer med en
 * kode på SMS. [onGlem] er null, når Firebase-projektet er bygget ind i appen.
 */
@Composable
fun LoginSkaerm(
    projekt: String,
    arbejder: Boolean,
    fejl: String?,
    besked: String?,
    sms: SmsVenter?,
    h: LoginHandlinger,
    onGlem: (() -> Unit)?,
    start: LoginSide = LoginSide.VALG,
    /** Tilbage til valget mellem forælder og barn. */
    onTilbage: (() -> Unit)? = null,
    /** Telefonen er et barns, ikke en forælders. */
    onBarn: (() -> Unit)? = null,
) {
    var side by rememberSaveable { mutableStateOf(start) }
    val vis = if (sms != null) LoginSide.TELEFON else side
    AnimatedContent(vis, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "login") { s ->
        when (s) {
            LoginSide.VALG -> LoginValg(projekt, arbejder, fejl, besked, h, onGlem, onTilbage, onBarn, onSide = { side = it; h.lukFejl() })
            LoginSide.EMAIL -> {
                BackHandler { side = LoginSide.VALG; h.lukFejl() }
                EmailSkaerm(arbejder, fejl, besked, h, onTilbage = { side = LoginSide.VALG; h.lukFejl() })
            }
            LoginSide.TELEFON -> {
                val tilbage = { if (sms != null) h.annullerSms() else { side = LoginSide.VALG; h.lukFejl() } }
                BackHandler(onBack = tilbage)
                TelefonSkaerm(arbejder, fejl, besked, sms, h, onTilbage = tilbage)
            }
        }
    }
}

@Composable
private fun Beskeder(fejl: String?, besked: String?, h: LoginHandlinger) {
    FejlBoks(fejl, h.lukFejl)
    if (besked != null) Banner(besked, tone = Tone.GOD, ikon = Icons.Rounded.Mail, onLuk = h.lukBesked)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoginValg(
    projekt: String,
    arbejder: Boolean,
    fejl: String?,
    besked: String?,
    h: LoginHandlinger,
    onGlem: (() -> Unit)?,
    onTilbage: (() -> Unit)?,
    onBarn: (() -> Unit)?,
    onSide: (LoginSide) -> Unit,
) {
    var spoerg by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            if (onTilbage != null) {
                TopAppBar(
                    title = {},
                    navigationIcon = { IconButton(onClick = onTilbage) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Tilbage") } },
                    colors = topbjaelkeFarver(),
                )
            }
        },
        bottomBar = {
            Bundknapper {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    StorKnap("Fortsæt med Google", h.google, arbejder = arbejder, ikon = Icons.Rounded.AccountCircle)
                    StorKnap("Fortsæt med e-mail", { onSide(LoginSide.EMAIL) }, enabled = !arbejder, ikon = Icons.Rounded.Mail, tonal = true)
                    StorKnap("Fortsæt med telefonnummer", { onSide(LoginSide.TELEFON) }, enabled = !arbejder, ikon = Icons.Rounded.Phone, tonal = true)
                }
                if (onBarn != null) {
                    TextButton(onClick = onBarn, enabled = !arbejder) {
                        Icon(Icons.Rounded.ChildCare, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("Det er mit barns telefon")
                    }
                }
                if (onGlem != null) TextButton(onClick = { spoerg = true }) { Text("Brug et andet Firebase-projekt") }
            }
        },
    ) { indre ->
        Column(
            Modifier.fillMaxSize().padding(indre).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(if (onTilbage != null) 0.dp else 48.dp))
            HeroIkon(Icons.Rounded.Person)
            Overskrift(
                "Log ind som forælder",
                "Vælg, hvordan du vil logge ind. Kontoen viser bare, at det er dig, så kun du og den anden forælder kan se børnenes telefoner.",
            )
            Maerke("Firebase-projekt: $projekt", ikon = Icons.Rounded.Cloud)
            Beskeder(fejl, besked, h)
        }
    }
    if (spoerg && onGlem != null) {
        BekraeftDialog(
            "Glem opsætningen?",
            "Telefonen glemmer forbindelsen til \"$projekt\". Data i projektet bliver ikke slettet.",
            "Glem",
            onJa = onGlem,
            onLuk = { spoerg = false },
            ikon = Icons.Rounded.Cloud,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EmailSkaerm(arbejder: Boolean, fejl: String?, besked: String?, h: LoginHandlinger, onTilbage: () -> Unit) {
    var opret by rememberSaveable { mutableStateOf(false) }
    var navn by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    val kode = rememberTextFieldState()
    var visKode by rememberSaveable { mutableStateOf(false) }
    val udfoer = {
        val k = kode.text.toString()
        if (opret) h.emailOpret(navn, email, k) else h.emailLogInd(email, k)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onTilbage) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Tilbage") } },
                colors = topbjaelkeFarver(),
            )
        },
        bottomBar = {
            Bundknapper {
                StorKnap(if (opret) "Opret konto" else "Log ind", udfoer, arbejder = arbejder)
            }
        },
    ) { indre ->
        Column(
            Modifier.fillMaxSize().padding(indre).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            HeroIkon(Icons.Rounded.Mail)
            Overskrift(
                if (opret) "Opret en konto" else "Log ind med e-mail",
                if (opret) {
                    "Vi sender en mail, så du kan bekræfte din e-mail. Så kan den anden forælder også invitere dig med den."
                } else {
                    "Brug den e-mail og adgangskode, du oprettede kontoen med."
                },
            )
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !opret,
                    onClick = { opret = false; h.lukFejl() },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text("Log ind") }
                SegmentedButton(
                    selected = opret,
                    onClick = { opret = true; h.lukFejl() },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text("Ny konto") }
            }
            Beskeder(fejl, besked, h)
            if (opret) {
                OutlinedTextField(
                    value = navn,
                    onValueChange = { navn = it.take(60) },
                    label = { Text("Dit navn") },
                    placeholder = { Text("Fx Mor eller Jonas") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OutlinedTextField(
                value = email,
                onValueChange = { email = it.trim().take(120) },
                label = { Text("E-mail") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedSecureTextField(
                state = kode,
                label = { Text("Adgangskode") },
                supportingText = if (opret) ({ Text("Mindst 6 tegn") }) else null,
                shape = RoundedCornerShape(16.dp),
                inputTransformation = InputTransformation.maxLengthTrim(100),
                textObfuscationMode = if (visKode) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                trailingIcon = {
                    IconButton(onClick = { visKode = !visKode }) {
                        Icon(
                            if (visKode) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (visKode) "Skjul adgangskode" else "Vis adgangskode",
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                onKeyboardAction = { udfoer() },
                modifier = Modifier.fillMaxWidth(),
            )
            if (!opret) {
                TextButton(onClick = { h.glemtAdgangskode(email) }, enabled = !arbejder, modifier = Modifier.align(Alignment.End)) {
                    Text("Glemt adgangskode?")
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TelefonSkaerm(
    arbejder: Boolean,
    fejl: String?,
    besked: String?,
    sms: SmsVenter?,
    h: LoginHandlinger,
    onTilbage: () -> Unit,
) {
    var navn by rememberSaveable { mutableStateOf("") }
    var nummer by rememberSaveable { mutableStateOf("") }
    var kode by rememberSaveable(sms?.nummer) { mutableStateOf("") }
    val venter = sms?.sendt == true

    // Når alle 6 cifre er skrevet, logges der ind med det samme, som i Googles apps.
    LaunchedEffect(kode) { if (venter && kode.length == 6) h.bekraeftSms(kode) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onTilbage) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Tilbage") } },
                colors = topbjaelkeFarver(),
            )
        },
        bottomBar = {
            Bundknapper {
                if (venter) {
                    StorKnap("Bekræft", { h.bekraeftSms(kode) }, enabled = kode.length == 6, arbejder = arbejder)
                    TextButton(onClick = h.gensendSms, enabled = !arbejder) { Text("Send koden igen") }
                } else {
                    StorKnap("Send kode", { h.sendSms(nummer, navn) }, enabled = nummer.isNotBlank(), arbejder = arbejder, ikon = Icons.Rounded.Sms)
                }
            }
        },
    ) { indre ->
        Column(
            Modifier.fillMaxSize().padding(indre).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            HeroIkon(if (venter) Icons.Rounded.Sms else Icons.Rounded.Phone)
            if (venter) {
                Overskrift("Skriv koden", "Vi har sendt en SMS med en kode på 6 cifre til ${visTelefon(sms.nummer).replace(' ', '\u00A0')}.")
                Beskeder(fejl, besked, h)
                OutlinedTextField(
                    value = kode,
                    onValueChange = { kode = it.filter(Char::isDigit).take(6) },
                    label = { Text("Kode") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    textStyle = TextStyle(fontSize = 28.sp, letterSpacing = 10.sp, textAlign = TextAlign.Center),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { h.bekraeftSms(kode) }),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = h.annullerSms, modifier = Modifier.align(Alignment.Start)) { Text("Skift nummer") }
            } else {
                Overskrift(
                    "Log ind med telefonnummer",
                    "Vi sender en kode på SMS. Skriv også dit navn, så den anden forælder kan se, hvem du er.",
                )
                Beskeder(fejl, besked, h)
                OutlinedTextField(
                    value = navn,
                    onValueChange = { navn = it.take(60) },
                    label = { Text("Dit navn") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = nummer,
                    onValueChange = { nummer = it.filter { c -> c.isDigit() || c in "+ -" }.take(20) },
                    label = { Text("Telefonnummer") },
                    prefix = if (nummer.startsWith("+") || nummer.startsWith("00")) null else ({ Text("+45 ") }),
                    supportingText = { Text("Andre lande: skriv nummeret med + foran") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { h.sendSms(nummer, navn) }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Der kan komme en kort kontrol fra Google, før SMS'en sendes. Almindelige SMS-takster gælder.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            Spacer(Modifier.size(8.dp))
        }
    }
}

/** Banner, der beder en forælder med e-mail-login om at bekræfte sin e-mail. */
@Composable
fun BekraeftEmailBanner(email: String, onTjek: () -> Unit, onSendIgen: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Banner(
            "Tryk på linket i mailen, vi har sendt til $email. Så kan du tage imod en invitation fra den anden forælder.",
            titel = "Bekræft din e-mail",
            tone = Tone.INFO,
            ikon = Icons.Rounded.Mail,
            handling = "Jeg har bekræftet" to onTjek,
        )
        TextButton(onClick = onSendIgen, modifier = Modifier.padding(start = 8.dp)) { Text("Send mailen igen") }
    }
}

/** Familien kunne ikke hentes, fx uden net eller med forkerte sikkerhedsregler. */
@Composable
fun IndlaesFejlSkaerm(fejl: String, arbejder: Boolean, onProevIgen: () -> Unit, onLogUd: () -> Unit) {
    Scaffold(
        bottomBar = {
            Bundknapper {
                StorKnap("Prøv igen", onProevIgen, arbejder = arbejder, ikon = Icons.Rounded.Refresh)
                TextButton(onClick = onLogUd, enabled = !arbejder) { Text("Log ud") }
            }
        },
    ) { indre ->
        Column(
            Modifier.fillMaxSize().padding(indre).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(48.dp))
            HeroIkon(
                Icons.Rounded.CloudOff,
                farve = MaterialTheme.colorScheme.errorContainer,
                indhold = MaterialTheme.colorScheme.onErrorContainer,
            )
            Overskrift("Familien kunne ikke hentes", "Tjek, at telefonen er på nettet, og prøv igen.")
            Banner(fejl, tone = Tone.FEJL)
        }
    }
}
