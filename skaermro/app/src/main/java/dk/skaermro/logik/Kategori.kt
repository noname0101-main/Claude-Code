package dk.skaermro.logik

/*
 * Kategorier af apps, som forældrene kan spærre på én gang. Barnets telefon
 * finder kategorien ud fra det, appen selv fortæller Android, og en liste
 * over kendte apps. Det er ikke perfekt: en app, der ikke siger, hvad den er,
 * og ikke står på listen, kommer ikke med.
 */

enum class Kategori(val noegle: String, val navn: String, val emoji: String, val eksempler: String) {
    SPIL("spil", "Spil", "🎮", "Roblox, Minecraft, Brawl Stars …"),
    SOCIALE("sociale", "Sociale medier", "💬", "TikTok, Instagram, Snapchat …"),
    VIDEO("video", "Video og streaming", "📺", "YouTube, Netflix, Twitch …"),
    BROWSER("browser", "Internet-browsere", "🌐", "Chrome, Firefox, Samsung Internet …"),
    KAMERA("kamera", "Kamera", "📷", "Telefonens kamera-app"),
    ;

    companion object {
        fun fra(noegle: String?): Kategori? = entries.firstOrNull { it.noegle == noegle }
    }
}

// ApplicationInfo.CATEGORY_* fra Android
const val ANDROID_SPIL = 0
const val ANDROID_VIDEO = 2
const val ANDROID_SOCIAL = 4

/** Kendte apps, hvis kategori ikke altid står i appen selv (eller står forkert). */
val kendteKategorier: Map<String, Kategori> = buildMap {
    listOf(
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", // TikTok
        "com.instagram.android", "com.instagram.barcelona", // Instagram, Threads
        "com.snapchat.android",
        "com.facebook.katana", "com.facebook.lite",
        "com.twitter.android",
        "com.reddit.frontpage",
        "com.pinterest",
        "com.discord",
        "com.bereal.ft",
        "com.tumblr",
    ).forEach { put(it, Kategori.SOCIALE) }
    listOf(
        "com.google.android.youtube",
        "com.google.android.apps.youtube.kids",
        "com.netflix.mediaclient",
        "com.disney.disneyplus",
        "tv.twitch.android.app",
        "com.amazon.avod.thirdpartyclient",
    ).forEach { put(it, Kategori.VIDEO) }
    listOf(
        "com.roblox.client",
        "com.mojang.minecraftpe",
        "com.supercell.brawlstars",
        "com.supercell.clashroyale",
        "com.supercell.clashofclans",
        "com.epicgames.fortnite",
    ).forEach { put(it, Kategori.SPIL) }
    listOf(
        "com.android.chrome",
        "org.mozilla.firefox",
        "com.opera.browser",
        "com.opera.mini.native",
        "com.brave.browser",
        "com.microsoft.emmx",
        "com.sec.android.app.sbrowser",
        "com.duckduckgo.mobile.android",
    ).forEach { put(it, Kategori.BROWSER) }
    listOf(
        "com.android.camera",
        "com.android.camera2",
        "com.google.android.GoogleCamera",
        "com.sec.android.app.camera",
    ).forEach { put(it, Kategori.KAMERA) }
}

/**
 * Appens kategori.
 *
 * @param androidKategori ApplicationInfo.category (-1, hvis appen ikke har nogen)
 * @param erSpil appen er markeret som et spil (FLAG_IS_GAME)
 * @param erBrowser appen kan åbne almindelige internetadresser
 * @param erKamera appen er en kamera-app
 */
fun kategoriFor(pakke: String, androidKategori: Int, erSpil: Boolean, erBrowser: Boolean, erKamera: Boolean): Kategori? {
    kendteKategorier[pakke]?.let { return it }
    return when {
        erBrowser -> Kategori.BROWSER
        erKamera -> Kategori.KAMERA
        erSpil || androidKategori == ANDROID_SPIL -> Kategori.SPIL
        androidKategori == ANDROID_SOCIAL -> Kategori.SOCIALE
        androidKategori == ANDROID_VIDEO -> Kategori.VIDEO
        else -> null
    }
}
