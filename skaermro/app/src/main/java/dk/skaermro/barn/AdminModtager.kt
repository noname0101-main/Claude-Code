package dk.skaermro.barn

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent

/**
 * Enhedsadministrator: så længe den er slået til, kan Skærmro ikke afinstalleres.
 * Slås den fra, får forældrene besked.
 */
class AdminModtager : DeviceAdminReceiver() {

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "Hvis du slår det her fra, får dine forældre besked."

    override fun onDisabled(context: Context, intent: Intent) {
        StatusArbejder.nu(context)
    }

    override fun onEnabled(context: Context, intent: Intent) {
        StatusArbejder.nu(context)
    }
}
