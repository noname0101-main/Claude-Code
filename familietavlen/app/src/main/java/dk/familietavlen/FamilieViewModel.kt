package dk.familietavlen

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dk.familietavlen.data.Lager
import dk.familietavlen.data.eksempelFamilie
import dk.familietavlen.logik.fortrydUdfoert
import dk.familietavlen.logik.gemBegivenhed
import dk.familietavlen.logik.gemBeloenning
import dk.familietavlen.logik.gemMedlem
import dk.familietavlen.logik.gemOpgave
import dk.familietavlen.logik.indloes
import dk.familietavlen.logik.markerUdfoert
import dk.familietavlen.logik.rydKoebte
import dk.familietavlen.logik.skiftVare
import dk.familietavlen.logik.sletBegivenhed
import dk.familietavlen.logik.sletBeloenning
import dk.familietavlen.logik.sletMedlem
import dk.familietavlen.logik.sletOpgave
import dk.familietavlen.logik.sletVare
import dk.familietavlen.logik.tilfoejVare
import dk.familietavlen.model.Begivenhed
import dk.familietavlen.model.Beloenning
import dk.familietavlen.model.FamilieData
import dk.familietavlen.model.Medlem
import dk.familietavlen.model.Opgave
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/**
 * Holder familiens data, mens appen kører, og gemmer hver ændring.
 * Selve reglerne ligger i logik/Familielogik.kt.
 */
class FamilieViewModel(app: Application) : AndroidViewModel(app), Handlinger {

    private val lager = Lager(File(app.filesDir, "familie.json"))
    private val gemmekoe = Channel<FamilieData>(Channel.CONFLATED)

    private val _data = MutableStateFlow(FamilieData())
    val data: StateFlow<FamilieData> = _data.asStateFlow()

    private val _indlaest = MutableStateFlow(false)
    val indlaest: StateFlow<Boolean> = _indlaest.asStateFlow()

    private val _idag = MutableStateFlow(LocalDate.now())
    val idag: StateFlow<LocalDate> = _idag.asStateFlow()

    init {
        viewModelScope.launch {
            _data.value = withContext(Dispatchers.IO) { lager.hent() }
            _indlaest.value = true
            // Gem altid den nyeste udgave. Kommer der flere ændringer hurtigt efter
            // hinanden, gemmes kun den sidste.
            for (d in gemmekoe) withContext(Dispatchers.IO) { lager.gem(d) }
        }
    }

    /** Kaldes, når appen kommer frem igen, så "i dag" også passer efter midnat. */
    fun opdaterDato() {
        _idag.value = LocalDate.now()
    }

    private fun aendr(aendring: FamilieData.() -> FamilieData) {
        if (!_indlaest.value) return
        val ny = _data.value.aendring()
        if (ny == _data.value) return
        _data.value = ny
        gemmekoe.trySend(ny)
    }

    // Opgaver
    override fun gemOpgave(o: Opgave) = aendr { gemOpgave(o) }
    override fun sletOpgave(id: String) = aendr { sletOpgave(id) }
    override fun markerUdfoert(o: Opgave, medlemId: String) = aendr { markerUdfoert(o, medlemId, _idag.value) }
    override fun fortrydUdfoert(o: Opgave, medlemId: String?) = aendr { fortrydUdfoert(o, medlemId, _idag.value) }

    /** Fjerner engangsopgaver, der er klaret. */
    override fun rydKlarede(ids: Collection<String>) = aendr { ids.fold(this) { d, id -> d.sletOpgave(id) } }

    // Indkøb
    override fun tilfoejVare(navn: String) = aendr { tilfoejVare(navn) }
    override fun skiftVare(id: String) = aendr { skiftVare(id) }
    override fun sletVare(id: String) = aendr { sletVare(id) }
    override fun rydKoebte() = aendr { rydKoebte() }

    // Kalender
    override fun gemBegivenhed(b: Begivenhed) = aendr { gemBegivenhed(b) }
    override fun sletBegivenhed(id: String) = aendr { sletBegivenhed(id) }

    // Familie og point
    override fun gemMedlem(m: Medlem) = aendr { gemMedlem(m) }
    override fun sletMedlem(id: String) = aendr { sletMedlem(id) }
    override fun gemBeloenning(b: Beloenning) = aendr { gemBeloenning(b) }
    override fun sletBeloenning(id: String) = aendr { sletBeloenning(id) }
    override fun indloes(medlemId: String, b: Beloenning) = aendr { indloes(medlemId, b, _idag.value) }

    override fun indlaesEksempler() = aendr { eksempelFamilie(_idag.value) }
    override fun startForfra() = aendr { FamilieData() }
}
