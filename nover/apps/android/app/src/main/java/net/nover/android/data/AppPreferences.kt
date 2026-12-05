package net.nover.android.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import net.nover.android.core.api.NoverJson
import net.nover.android.core.tunnel.DnsMode
import net.nover.android.core.tunnel.ServerRef

/** Non-secret settings. Every value here has a working effect in the app. */
class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("nover_settings", Context.MODE_PRIVATE)

    private val _autoConnect = MutableStateFlow(prefs.getBoolean(K_AUTO_CONNECT, false))
    val autoConnect: StateFlow<Boolean> = _autoConnect.asStateFlow()

    private val _alerts = MutableStateFlow(prefs.getBoolean(K_ALERTS, false))

    /** Notifications when the connection is established, lost or fails. */
    val connectionAlerts: StateFlow<Boolean> = _alerts.asStateFlow()

    private val _dnsMode = MutableStateFlow(
        if (prefs.getString(K_DNS_MODE, null) == DnsMode.Custom.name) DnsMode.Custom else DnsMode.Nover,
    )
    val dnsMode: StateFlow<DnsMode> = _dnsMode.asStateFlow()

    private val _customDns = MutableStateFlow(
        prefs.getString(K_CUSTOM_DNS, "").orEmpty().split(',').filter(String::isNotBlank),
    )
    val customDns: StateFlow<List<String>> = _customDns.asStateFlow()

    private val _selectedServer = MutableStateFlow(readServer())

    /** The server the user picked (or last connected to). */
    val selectedServer: StateFlow<ServerRef?> = _selectedServer.asStateFlow()

    private val _developerApiUrl = MutableStateFlow(prefs.getString(K_DEV_API_URL, "").orEmpty())

    /** Debug builds only (ApiConfig ignores it otherwise). */
    val developerApiUrl: StateFlow<String> = _developerApiUrl.asStateFlow()

    private val _appLock = MutableStateFlow(prefs.getBoolean(K_APP_LOCK, false))

    /** Ask for biometrics or the device PIN to open NOVER (ui/lock). */
    val appLock: StateFlow<Boolean> = _appLock.asStateFlow()

    private val _secureScreen = MutableStateFlow(prefs.getBoolean(K_SECURE_SCREEN, false))

    /** FLAG_SECURE: no screenshots, no content in the recent-apps overview. */
    val secureScreen: StateFlow<Boolean> = _secureScreen.asStateFlow()

    private val _excludedApps = MutableStateFlow(prefs.getStringSet(K_EXCLUDED_APPS, emptySet()).orEmpty().toSet())

    /** Packages that bypass the tunnel (split tunnelling); applied when a tunnel starts. */
    val excludedApps: StateFlow<Set<String>> = _excludedApps.asStateFlow()

    private val _keepHistory = MutableStateFlow(prefs.getBoolean(K_KEEP_HISTORY, true))

    /** Keep the connection history on this device (data/ConnectionHistory). */
    val keepHistory: StateFlow<Boolean> = _keepHistory.asStateFlow()

    var notificationPermissionRequested: Boolean
        get() = prefs.getBoolean(K_NOTIF_ASKED, false)
        set(value) = prefs.edit { putBoolean(K_NOTIF_ASKED, value) }

    fun setAutoConnect(value: Boolean) {
        prefs.edit { putBoolean(K_AUTO_CONNECT, value) }
        _autoConnect.value = value
    }

    fun setConnectionAlerts(value: Boolean) {
        prefs.edit { putBoolean(K_ALERTS, value) }
        _alerts.value = value
    }

    fun setDns(mode: DnsMode, custom: List<String>) {
        prefs.edit {
            putString(K_DNS_MODE, mode.name)
            putString(K_CUSTOM_DNS, custom.joinToString(","))
        }
        _dnsMode.value = mode
        _customDns.value = custom
    }

    fun setSelectedServer(server: ServerRef?) {
        prefs.edit {
            if (server == null) remove(K_SERVER) else putString(K_SERVER, NoverJson.encodeToString(ServerRef.serializer(), server))
        }
        _selectedServer.value = server
    }

    fun setAppLock(value: Boolean) {
        prefs.edit { putBoolean(K_APP_LOCK, value) }
        _appLock.value = value
    }

    fun setSecureScreen(value: Boolean) {
        prefs.edit { putBoolean(K_SECURE_SCREEN, value) }
        _secureScreen.value = value
    }

    fun setExcludedApps(packages: Set<String>) {
        val copy = packages.toSet()
        prefs.edit { putStringSet(K_EXCLUDED_APPS, copy) }
        _excludedApps.value = copy
    }

    fun setKeepHistory(value: Boolean) {
        prefs.edit { putBoolean(K_KEEP_HISTORY, value) }
        _keepHistory.value = value
    }

    fun setDeveloperApiUrl(url: String) {
        prefs.edit { putString(K_DEV_API_URL, url) }
        _developerApiUrl.value = url
    }

    private fun readServer(): ServerRef? {
        val text = prefs.getString(K_SERVER, null) ?: return null
        return try {
            NoverJson.decodeFromString(ServerRef.serializer(), text)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private companion object {
        const val K_AUTO_CONNECT = "auto_connect"
        const val K_ALERTS = "connection_alerts"
        const val K_DNS_MODE = "dns_mode"
        const val K_CUSTOM_DNS = "custom_dns"
        const val K_SERVER = "selected_server"
        const val K_DEV_API_URL = "developer_api_url"
        const val K_NOTIF_ASKED = "notification_permission_requested"
        const val K_APP_LOCK = "app_lock"
        const val K_SECURE_SCREEN = "secure_screen"
        const val K_EXCLUDED_APPS = "excluded_apps"
        const val K_KEEP_HISTORY = "keep_history"
    }
}
