package dk.skaermro.barn

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import android.provider.MediaStore
import android.provider.Settings
import android.provider.Telephony
import android.view.inputmethod.InputMethodManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import dk.skaermro.logik.Brugsbegivenhed
import dk.skaermro.logik.Brugstype
import dk.skaermro.logik.Kategori
import dk.skaermro.logik.MINUT
import dk.skaermro.logik.forbrugPrApp
import dk.skaermro.logik.kategoriFor
import dk.skaermro.logik.startAfDag
import dk.skaermro.model.AppInfo
import dk.skaermro.model.Beskyttelse
import dk.skaermro.model.Enhed
import dk.skaermro.model.Placering
import dk.skaermro.opsaetning.Lager
import kotlinx.coroutines.tasks.await
import java.io.ByteArrayOutputStream
import java.time.LocalDate

/** Det, Skærmro skal vide om barnets telefon. */
object Telefon {

    fun harBrugsadgang(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        val tilstand = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        }
        return tilstand == AppOpsManager.MODE_ALLOWED
    }

    fun harTilgaengelighed(ctx: Context): Boolean {
        val navn = ComponentName(ctx, VagtTjeneste::class.java).flattenToString()
        val slaaetTil = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return slaaetTil.split(':').any { it.equals(navn, ignoreCase = true) }
    }

    fun adminKomponent(ctx: Context) = ComponentName(ctx, AdminModtager::class.java)

    fun erAdministrator(ctx: Context): Boolean =
        ctx.getSystemService(DevicePolicyManager::class.java).isAdminActive(adminKomponent(ctx))

    fun harForgrundsPlacering(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Præcis placering (GPS). Fra Android 12 kan man give Skærmro lov til kun at se omtrent, hvor telefonen er. */
    fun harPraecisPlacering(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun harPlacering(ctx: Context): Boolean = harForgrundsPlacering(ctx) && (
        Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        )

    fun harNotifikationer(ctx: Context): Boolean = NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    fun beskyttelse(ctx: Context) = Beskyttelse(
        brugsadgang = harBrugsadgang(ctx),
        tilgaengelighed = harTilgaengelighed(ctx),
        administrator = erAdministrator(ctx),
        placering = harPlacering(ctx),
        notifikationer = harNotifikationer(ctx),
    )

    /** Millisekunder pr. app i dag. Tom, hvis Skærmro ikke har brugsadgang. */
    fun forbrugIDag(ctx: Context): Map<String, Long> =
        forbrug(ctx, startAfDag(LocalDate.now()), System.currentTimeMillis()) ?: emptyMap()

    /**
     * Millisekunder pr. app i perioden. null, hvis der ingen målinger er (ingen
     * brugsadgang, eller Android har allerede slettet dem for en gammel dag).
     */
    fun forbrug(ctx: Context, fra: Long, til: Long): Map<String, Long>? {
        if (!harBrugsadgang(ctx)) return null
        val usm = ctx.getSystemService(UsageStatsManager::class.java)
        val liste = ArrayList<Brugsbegivenhed>()
        val haendelser = usm.queryEvents(fra, til) ?: return null
        val e = UsageEvents.Event()
        var noget = false
        while (haendelser.hasNextEvent()) {
            haendelser.getNextEvent(e)
            noget = true
            val type = when (e.eventType) {
                AKTIVITET_FREM -> Brugstype.FREM
                AKTIVITET_VAEK -> Brugstype.VAEK
                SKAERM_SLUKKET, SLUKKET -> Brugstype.SKAERM_SLUKKET
                else -> null
            } ?: continue
            liste += Brugsbegivenhed(e.packageName ?: "", type, e.timeStamp)
        }
        return if (noget) forbrugPrApp(liste, fra, til) else null
    }

    /**
     * Skærmtid i minutter for de seneste 6 dage før i dag. Gamle dage ændrer sig
     * ikke, så de gemmes og regnes kun ud én gang.
     */
    fun tidligereDage(ctx: Context, lager: Lager, altid: Set<String>, idag: LocalDate = LocalDate.now()): Map<String, Int> {
        val dage = (1L..6L).map { idag.minusDays(it) }
        val gemt = lager.dagsforbrug.filterKeys { k -> dage.any { it.toString() == k } }.toMutableMap()
        for (d in dage) {
            if (d.toString() in gemt) continue
            val f = forbrug(ctx, startAfDag(d), startAfDag(d.plusDays(1))) ?: continue
            gemt[d.toString()] = (f.filterKeys { it !in altid }.values.sum() / MINUT).toInt()
        }
        if (gemt != lager.dagsforbrug) lager.dagsforbrug = gemt
        return gemt
    }

    /** Appens logo som et lille WebP-billede, så forældrene kan se det. */
    fun ikon(ctx: Context, pakke: String, px: Int = 96): ByteArray? = runCatching {
        val billede = ctx.packageManager.getApplicationIcon(pakke).toBitmap(px, px, Bitmap.Config.ARGB_8888)
        ByteArrayOutputStream().use { ud ->
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            billede.compress(format, 90, ud)
            ud.toByteArray()
        }
    }.getOrNull()

    // UsageEvents.Event: ACTIVITY_RESUMED, ACTIVITY_PAUSED, SCREEN_NON_INTERACTIVE, DEVICE_SHUTDOWN
    private const val AKTIVITET_FREM = 1
    private const val AKTIVITET_VAEK = 2
    private const val SKAERM_SLUKKET = 16
    private const val SLUKKET = 26

    /** Apps, barnet kan åbne fra startskærmen. */
    fun installeredeApps(ctx: Context): List<AppInfo> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it != ctx.packageName }
            .map { AppInfo(it, appNavn(ctx, it)) }
            .sortedBy { it.navn.lowercase() }
    }

    /** Pakkenavnene på apps, barnet kan åbne fra startskærmen. Hurtigere end [installeredeApps], fordi navnene ikke hentes. */
    fun startbarePakker(ctx: Context): Set<String> =
        ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }
            .filter { it != ctx.packageName }
            .toSet()

    fun appNavn(ctx: Context, pakke: String): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pakke, 0)).toString()
    }.getOrDefault(pakke)

    private fun pakkerFor(ctx: Context, intent: Intent): List<String> =
        ctx.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }

    /** Alle apps, der kan åbne [intent], ikke kun standard-appen. */
    private fun alleFor(ctx: Context, intent: Intent): Set<String> = runCatching {
        ctx.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL).map { it.activityInfo.packageName }.toSet()
    }.getOrDefault(emptySet())

    /** Har appen et ikon på startskærmen? Kun sådanne apps kan være "nye". */
    fun harStartikon(ctx: Context, pakke: String): Boolean =
        runCatching { ctx.packageManager.getLaunchIntentForPackage(pakke) != null }.getOrDefault(false)

    private val kendteButikker = setOf(
        "com.android.vending", // Google Play Butik
        "com.sec.android.app.samsungapps", // Galaxy Store
        "com.huawei.appmarket", // AppGallery
        "com.xiaomi.market", "com.xiaomi.mipicks", // GetApps
        "com.heytap.market", "com.oppo.market", // OPPO og OnePlus
        "com.bbk.appstore", // vivo
        "com.amazon.venezia", // Amazon Appstore
        "org.fdroid.fdroid",
        "com.aurora.store",
        "com.apkpure.aegon",
        "com.uptodown",
    )

    /** Androids installationsprogram. På Android 8 og 9 viser det også tilladelser, så der spærres det ikke. */
    private val installere = setOf("com.google.android.packageinstaller", "com.android.packageinstaller")

    /**
     * App-butikker og det, der installerer apps: de kendte butikker, alt, der
     * kan åbne en app-side i en butik, og (på Android 10 og nyere)
     * installationsprogrammet, så barnet heller ikke kan installere en hentet APK-fil.
     */
    fun butikker(ctx: Context): Set<String> = buildSet {
        addAll(kendteButikker)
        addAll(alleFor(ctx, Intent(Intent.ACTION_VIEW, "market://details?id=${ctx.packageName}".toUri())))
        if (Build.VERSION.SDK_INT >= 29) {
            addAll(installere)
            addAll(alleFor(ctx, Intent(Intent.ACTION_VIEW).setDataAndType("content://${ctx.packageName}/app.apk".toUri(), APK)))
        }
        remove(ctx.packageName)
    }

    /** Apps, der kan åbne almindelige internetadresser. */
    fun browsere(ctx: Context): Set<String> =
        alleFor(ctx, Intent(Intent.ACTION_VIEW, "https://www.example.com/".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)) - ctx.packageName

    fun kameraer(ctx: Context): Set<String> =
        alleFor(ctx, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)) + alleFor(ctx, Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA))

    fun kategori(ctx: Context, pakke: String, browsere: Set<String>, kameraer: Set<String>): Kategori? {
        val info = runCatching { ctx.packageManager.getApplicationInfo(pakke, 0) }.getOrNull()
        @Suppress("DEPRECATION")
        val spil = info != null && (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        return kategoriFor(pakke, info?.category ?: -1, spil, pakke in browsere, pakke in kameraer)
    }

    private const val APK = "application/vnd.android.package-archive"

    /**
     * Apps, der aldrig spærres og ikke tæller med i skærmtiden: Skærmro selv,
     * startskærmen, telefon og SMS (så barnet altid kan ringe og skrive hjem),
     * tastaturer, Indstillinger og systemets egne vinduer.
     */
    fun altidTilladt(ctx: Context): Set<String> = buildSet {
        add(ctx.packageName)
        add("android")
        add("com.android.systemui")
        add("com.android.settings")
        add("com.google.android.permissioncontroller")
        add("com.android.permissioncontroller")
        add("com.google.android.packageinstaller")
        add("com.android.packageinstaller")
        add("com.android.emergency")
        add("com.google.android.apps.safetyhub")
        addAll(pakkerFor(ctx, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)))
        addAll(pakkerFor(ctx, Intent(Intent.ACTION_DIAL)))
        Telephony.Sms.getDefaultSmsPackage(ctx)?.let { add(it) }
        ctx.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList?.forEach { add(it.packageName) }
    }

    fun batteri(ctx: Context): Int? =
        ctx.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }

    /**
     * Hvor telefonen er lige nu, så præcist som muligt: GPS, wi-fi og mobilmaster.
     * GPS'en er højst tændt et halvt minut, og en placering fra det sidste halve
     * minut bruges igen, så det ikke koster meget strøm.
     */
    @SuppressLint("MissingPermission")
    suspend fun placering(ctx: Context): Placering? {
        if (!harForgrundsPlacering(ctx)) return null
        return runCatching {
            val klient = LocationServices.getFusedLocationProviderClient(ctx)
            val oenske = CurrentLocationRequest.Builder()
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                .setDurationMillis(30_000)
                .setMaxUpdateAgeMillis(30_000)
                .build()
            val l = klient.getCurrentLocation(oenske, null).await() ?: klient.lastLocation.await()
            l?.let { Placering(it.latitude, it.longitude, it.accuracy, it.time) }
        }.getOrNull()
    }

    fun enhed(): Enhed {
        val maerke = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val model = if (Build.MODEL.startsWith(Build.MANUFACTURER, ignoreCase = true)) Build.MODEL else "$maerke ${Build.MODEL}"
        return Enhed(model, Build.VERSION.SDK_INT)
    }
}
