package dk.skaermro.barn

import android.content.Context
import dk.skaermro.logik.AppFakta
import dk.skaermro.logik.Kategori
import dk.skaermro.model.Regler
import dk.skaermro.opsaetning.Lager

/**
 * Det, barnets telefon ved om apps: hvilke der er app-butikker, hvilken
 * kategori de hører til, og hvilke der er nye. Det huskes, indtil en app
 * installeres eller fjernes ([glem]), så spærringen er hurtig.
 *
 * Bruges kun fra én tråd ad gangen.
 */
class Kendskab(private val ctx: Context, private val lager: Lager) {

    private var butikker: Set<String>? = null
    private var browsere: Set<String>? = null
    private var kameraer: Set<String>? = null
    private val kategorier = HashMap<String, Kategori?>()
    private val startikoner = HashMap<String, Boolean>()

    /** En app er installeret, opdateret eller fjernet. */
    fun glem() {
        butikker = null
        browsere = null
        kameraer = null
        kategorier.clear()
        startikoner.clear()
    }

    fun erButik(pakke: String): Boolean = pakke in (butikker ?: Telefon.butikker(ctx).also { butikker = it })

    fun kategori(pakke: String): Kategori? {
        if (pakke in kategorier) return kategorier[pakke]
        val b = browsere ?: Telefon.browsere(ctx).also { browsere = it }
        val k = kameraer ?: Telefon.kameraer(ctx).also { kameraer = it }
        return Telefon.kategori(ctx, pakke, b, k).also { kategorier[pakke] = it }
    }

    /**
     * Apps, der var installeret, da forældrene slog "nye apps skal godkendes"
     * til. Regnes ud én gang og huskes, så det ikke hjælper at stille uret
     * tilbage bagefter. Apps, der er installeret efter tidspunktet, er nye,
     * også hvis telefonen først hører om reglen senere.
     */
    fun grundlag(regler: Regler): Set<String> {
        val fra = regler.nyeAppsFra ?: return emptySet()
        if (lager.grundFra == fra) return lager.grundApps
        val pm = ctx.packageManager
        val gamle = Telefon.startbarePakker(ctx).filter { p ->
            val installeret = runCatching { pm.getPackageInfo(p, 0).firstInstallTime }.getOrNull()
            installeret == null || installeret <= fra
        }.toSet()
        lager.grundApps = gamle
        lager.grundFra = fra
        return gamle
    }

    /** Er appen installeret, efter forældrene slog godkendelse til? Kun apps med et ikon på startskærmen tæller. */
    fun erNy(pakke: String, regler: Regler): Boolean {
        if (regler.nyeAppsFra == null || pakke == ctx.packageName || pakke in grundlag(regler)) return false
        return startikoner.getOrPut(pakke) { Telefon.harStartikon(ctx, pakke) }
    }

    fun fakta(pakke: String, regler: Regler): AppFakta = AppFakta(
        kategori = if (regler.spaerredeKategorier.isEmpty()) null else kategori(pakke),
        ny = erNy(pakke, regler),
        butik = regler.butikLaast && erButik(pakke),
    )
}
