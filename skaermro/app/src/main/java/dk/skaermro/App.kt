package dk.skaermro

import android.app.Application
import dk.skaermro.foraelder.BeskedTjeneste
import dk.skaermro.foraelder.HaendelsesArbejder
import dk.skaermro.opsaetning.Lager
import dk.skaermro.opsaetning.Rolle
import dk.skaermro.sky.Sky

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifikationer.opretKanaler(this)
        Sky.start(this)
        if (Lager(this).rolle == Rolle.FORAELDER) {
            HaendelsesArbejder.planlaeg(this)
            BeskedTjeneste.opdater(this)
        }
    }
}
