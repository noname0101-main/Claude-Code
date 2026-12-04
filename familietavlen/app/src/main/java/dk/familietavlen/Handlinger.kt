package dk.familietavlen

import dk.familietavlen.model.Begivenhed
import dk.familietavlen.model.Beloenning
import dk.familietavlen.model.Medlem
import dk.familietavlen.model.Opgave

/** Alt, hvad skærmene kan bede om at få ændret. FamilieViewModel gør det rigtigt. */
interface Handlinger {
    fun gemOpgave(o: Opgave)
    fun sletOpgave(id: String)
    fun markerUdfoert(o: Opgave, medlemId: String)
    fun fortrydUdfoert(o: Opgave, medlemId: String?)
    fun rydKlarede(ids: Collection<String>)

    fun tilfoejVare(navn: String)
    fun skiftVare(id: String)
    fun sletVare(id: String)
    fun rydKoebte()

    fun gemBegivenhed(b: Begivenhed)
    fun sletBegivenhed(id: String)

    fun gemMedlem(m: Medlem)
    fun sletMedlem(id: String)
    fun gemBeloenning(b: Beloenning)
    fun sletBeloenning(id: String)
    fun indloes(medlemId: String, b: Beloenning)

    fun indlaesEksempler()
    fun startForfra()
}
