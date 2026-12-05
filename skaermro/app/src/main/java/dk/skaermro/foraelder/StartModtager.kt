package dk.skaermro.foraelder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starter [BeskedTjeneste], når telefonen er tændt, eller når Skærmro er opdateret. */
class StartModtager : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        BeskedTjeneste.opdater(context.applicationContext)
    }
}
