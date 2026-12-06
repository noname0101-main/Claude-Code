package net.nover.android.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import net.nover.android.core.api.CheckStage
import net.nover.android.core.api.Server
import net.nover.android.core.servers.CountryGroup
import net.nover.android.core.servers.WorldMapLayout
import net.nover.android.core.tunnel.CheckFailure
import net.nover.android.core.tunnel.Throughput
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.VpnError
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState
import net.nover.android.data.DeviceSetup
import net.nover.android.data.ServerListState
import net.nover.android.ui.auth.FormState
import net.nover.android.ui.auth.LoginActions
import net.nover.android.ui.auth.LoginContent
import net.nover.android.ui.dashboard.DashboardActions
import net.nover.android.ui.dashboard.DashboardContent
import net.nover.android.ui.dashboard.DashboardUi
import net.nover.android.ui.servers.ServersActions
import net.nover.android.ui.servers.ServersContent
import net.nover.android.ui.servers.ServersUi
import net.nover.android.ui.settings.SettingsActions
import net.nover.android.ui.settings.SettingsContent
import net.nover.android.ui.settings.SettingsUi
import net.nover.android.core.history.HistoryEntry
import net.nover.android.core.history.HistoryOutcome
import net.nover.android.core.security.SecurityCheck
import net.nover.android.core.security.SecurityInputs
import net.nover.android.core.tunnel.DnsMode
import net.nover.android.ui.help.HelpContent
import net.nover.android.ui.help.HelpLinks
import net.nover.android.ui.history.HistoryContent
import net.nover.android.ui.lock.LockContent
import net.nover.android.ui.lock.LockProblem
import net.nover.android.ui.security.LaunchableApp
import net.nover.android.ui.security.SecurityActions
import net.nover.android.ui.security.SecurityCheckContent
import net.nover.android.ui.security.SplitTunnelActions
import net.nover.android.ui.security.SplitTunnelContent
import net.nover.android.ui.security.SplitTunnelUi
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.time.ZoneOffset

/**
 * Renders the real screens on the JVM (Paparazzi/layoutlib) with test data,
 * in English and Danish. `./gradlew recordPaparazziDebug` writes the images
 * to `src/test/snapshots/images`; a plain test run only checks that every
 * screen composes.
 *
 * The servers, addresses and numbers below are fixtures for the pictures,
 * not NOVER locations: the app shows only what the API returns. Addresses are
 * from the documentation ranges (RFC 5737, RFC 3849) and NOVER's tunnel pools.
 */
@RunWith(Parameterized::class)
class ScreenshotTest(private val locale: String) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun locales() = listOf("en", "da")

        private val copenhagen = Server(
            id = "dk-cph-1", countryCode = "DK", country = "Denmark", city = "Copenhagen",
            status = Server.STATUS_ONLINE, load = 23, recommended = true, latitude = 55.68, longitude = 12.57,
        )
        private val stockholm = Server(
            id = "se-sto-1", countryCode = "SE", country = "Sweden", city = "Stockholm",
            status = Server.STATUS_ONLINE, load = 41, favorite = true, latitude = 59.33, longitude = 18.07,
        )
        private val frankfurt = Server(
            id = "de-fra-1", countryCode = "DE", country = "Germany", city = "Frankfurt",
            status = Server.STATUS_ONLINE, load = 12, latitude = 50.11, longitude = 8.68,
        )
        private val frankfurt2 = Server(
            id = "de-fra-2", countryCode = "DE", country = "Germany", city = "Frankfurt",
            status = Server.STATUS_MAINTENANCE, latitude = 50.11, longitude = 8.68,
        )
        private val amsterdam = Server(
            id = "nl-ams-1", countryCode = "NL", country = "Netherlands", city = "Amsterdam",
            status = Server.STATUS_ONLINE, load = 57, latitude = 52.37, longitude = 4.90,
        )
        private val newYork = Server(
            id = "us-nyc-1", countryCode = "US", country = "United States", city = "New York",
            status = Server.STATUS_ONLINE, load = 18, latitude = 40.71, longitude = -74.01,
        )
        private val singapore = Server(
            id = "sg-sin-1", countryCode = "SG", country = "Singapore", city = "Singapore",
            status = Server.STATUS_OFFLINE, latitude = 1.35, longitude = 103.82,
        )
        /** No location entered: listed, but not on the map. */
        private val zurich = Server(
            id = "ch-zrh-1", countryCode = "CH", country = "Switzerland", city = "Zurich",
            status = Server.STATUS_ONLINE, load = 33,
        )
        private val all = listOf(copenhagen, frankfurt, frankfurt2, amsterdam, stockholm, newYork, singapore, zurich)
        private val latency = mapOf("dk-cph-1" to 9, "se-sto-1" to 17, "de-fra-1" to 21, "nl-ams-1" to 24, "us-nyc-1" to 96, "ch-zrh-1" to 19)
        private val map = WorldMapLayout.of(all, latency)

        private fun dashboard(vpn: VpnState) = DashboardUi(
            vpn = vpn,
            selected = ServerRef.of(copenhagen),
            selectedServer = copenhagen,
            recommended = copenhagen,
            latency = latency,
            servers = ServerListState(servers = all, loaded = true),
            map = map,
            deviceSetup = DeviceSetup.Ready,
            hasDevice = true,
        )

        private val tunnel = listOf("10.64.0.2/32", "fd6e:6f76:6572::2/128")
    }

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6.copy(locale = locale),
        theme = "android:Theme.Material.NoActionBar",
        useDeviceResolution = true,
    )

    private fun snap(name: String, content: @Composable () -> Unit) {
        paparazzi.snapshot(name) {
            NoverTheme {
                Box(Modifier.fillMaxSize().background(NoverColors.Background)) { content() }
            }
        }
    }

    @Test
    fun dashboardDisconnected() = snap("dashboard_disconnected") {
        DashboardContent(dashboard(VpnState()), DashboardActions())
    }

    @Test
    fun dashboardConnecting() = snap("dashboard_connecting") {
        DashboardContent(
            dashboard(VpnState(phase = VpnPhase.Connecting, server = ServerRef.of(copenhagen), tunnelAddresses = tunnel)),
            DashboardActions(),
        )
    }

    @Test
    fun dashboardConnected() = snap("dashboard_connected") {
        DashboardContent(
            dashboard(
                VpnState(
                    phase = VpnPhase.Connected,
                    server = ServerRef.of(copenhagen),
                    connectedSince = SystemClock.elapsedRealtime() - (12 * 60 + 34) * 1000L,
                    tunnelAddresses = tunnel,
                    exitIp = "203.0.113.10",
                    rxBytes = 48_300_000,
                    txBytes = 6_200_000,
                    throughput = Throughput(24_100_000.0, 2_300_000.0),
                ),
            ),
            DashboardActions(),
        )
    }

    @Test
    fun dashboardError() = snap("dashboard_error") {
        DashboardContent(
            dashboard(VpnState(phase = VpnPhase.Error, server = ServerRef.of(copenhagen), error = VpnError.VerificationFailed(CheckFailure.NoAnswer(CheckStage.Dns)))),
            DashboardActions(),
        )
    }

    @Test
    fun dashboardNoServers() = snap("dashboard_no_servers") {
        DashboardContent(
            DashboardUi(servers = ServerListState(loaded = true), deviceSetup = DeviceSetup.Ready, hasDevice = true),
            DashboardActions(),
        )
    }

    @Test
    fun servers() = snap("servers") {
        ServersContent(
            ServersUi(
                groups = listOf(
                    CountryGroup("DK", "Denmark", listOf(copenhagen)),
                    CountryGroup("DE", "Germany", listOf(frankfurt, frankfurt2)),
                    CountryGroup("NL", "Netherlands", listOf(amsterdam)),
                    CountryGroup("SE", "Sweden", listOf(stockholm)),
                ),
                favorites = listOf(stockholm),
                recommended = copenhagen,
                latency = latency,
                selectedId = copenhagen.id,
                loaded = true,
                map = map,
            ),
            ServersActions(),
        )
    }

    @Test
    fun serversMapPlaceOpen() = snap("servers_map_open") {
        ServersContent(
            ServersUi(
                groups = listOf(CountryGroup("DE", "Germany", listOf(frankfurt, frankfurt2))),
                recommended = copenhagen,
                latency = latency,
                selectedId = copenhagen.id,
                loaded = true,
                map = map,
                vpn = VpnState(phase = VpnPhase.Connected, server = ServerRef.of(copenhagen)),
            ),
            ServersActions(initiallyOpenPlace = "de-fra-1,de-fra-2"),
        )
    }

    @Test
    fun login() = snap("login") {
        LoginContent(form = FormState(email = "you@example.com"), signOutReason = null, notice = null, developerApi = null, actions = LoginActions())
    }

    @Test
    fun settings() = snap("settings") {
        SettingsContent(
            SettingsUi(autoConnect = true, connectionAlerts = true, email = "you@example.com", showLanguage = true, version = "0.1.0"),
            SettingsActions(),
        )
    }

    @Test
    fun securityCheck() = snap("security_check") {
        val findings = SecurityCheck.evaluate(
            SecurityInputs(
                vpn = VpnState(VpnPhase.Connected, ServerRef.of(copenhagen), exitIp = "198.51.100.23"),
                systemFlagsSupported = true,
                alwaysOn = true,
                lockdown = false,
                dnsMode = DnsMode.Nover,
                customDns = emptyList(),
                privateDnsHost = null,
                excludedSelected = 1,
                excludedApplied = 1,
                deviceSecure = true,
                appLock = false,
                secureScreen = true,
            ),
        )
        SecurityCheckContent(findings, SecurityActions())
    }

    @Test
    fun splitTunnel() = snap("split_tunnel") {
        SplitTunnelContent(
            SplitTunnelUi(
                apps = listOf(
                    LaunchableApp("com.example.bank", "Example Bank"),
                    LaunchableApp("com.example.camera", "Camera"),
                    LaunchableApp("com.example.mail", "Mail"),
                    LaunchableApp("com.example.maps", "Maps"),
                ),
                selected = setOf("com.example.bank"),
                connected = true,
                pendingChange = true,
            ),
            SplitTunnelActions(),
        )
    }

    @Test
    fun history() = snap("history") {
        val day = 1_796_000_000_000L
        HistoryContent(
            keep = true,
            entries = listOf(
                HistoryEntry(day, day + 4_380_000, ServerRef.of(copenhagen), day + 3_000, 512_000_000, 48_000_000, HistoryOutcome.Ended),
                HistoryEntry(day - 7_200_000, day - 7_180_000, ServerRef.of(frankfurt), null, null, null, HistoryOutcome.Failed, "verification:dns"),
                HistoryEntry(day - 90_000_000, day - 90_000_000 + 600_000, ServerRef.of(stockholm), day - 90_000_000 + 2_000, 1_200_000, 300_000, HistoryOutcome.Ended),
                HistoryEntry(day - 95_000_000, day - 94_990_000, ServerRef.of(stockholm), null, null, null, HistoryOutcome.Cancelled),
            ),
            onBack = {},
            onKeep = {},
            onClear = {},
            zone = ZoneOffset.UTC,
        )
    }

    @Test
    fun help() = snap("help") {
        HelpContent(
            links = HelpLinks("https://example.com", "support@example.com"),
            version = "0.1.0",
            onBack = {},
            onSecurityCheck = {},
            onOpen = {},
            onMail = {},
            initiallyOpen = 0,
        )
    }

    @Test
    fun lock() = snap("lock") {
        LockContent(problem = LockProblem.Cancelled, onUnlock = {}, onTurnOff = {})
    }
}
