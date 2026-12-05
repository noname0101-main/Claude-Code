package net.nover.android.core.security

import net.nover.android.core.tunnel.DnsMode
import net.nover.android.core.tunnel.SplitTunnel
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityCheckTest {
    private val base = SecurityInputs(
        vpn = VpnState(VpnPhase.Connected, exitIp = "198.51.100.4"),
        systemFlagsSupported = true,
        alwaysOn = true,
        lockdown = true,
        dnsMode = DnsMode.Nover,
        customDns = emptyList(),
        privateDnsHost = null,
        excludedSelected = 0,
        excludedApplied = 0,
        deviceSecure = true,
        appLock = true,
        secureScreen = true,
    )

    private inline fun <reified T : Finding> List<Finding>.one(): T = filterIsInstance<T>().single()

    @Test
    fun `everything on is all good`() {
        val f = SecurityCheck.evaluate(base)
        assertEquals(8, f.size)
        assertTrue(f.all { it.level == Level.Good })
        assertEquals(0, SecurityCheck.toFix(f))
        assertEquals("198.51.100.4", f.one<Finding.Tunnel>().exitIp)
    }

    @Test
    fun `not connected is a problem and claims nothing about the exit`() {
        val f = SecurityCheck.evaluate(base.copy(vpn = VpnState(exitIp = "198.51.100.4")))
        val t = f.one<Finding.Tunnel>()
        assertEquals(Level.Bad, t.level)
        assertEquals(null, t.exitIp)
        assertEquals(Level.Info, f.one<Finding.Ipv6>().level)
        // Android only reports always-on while the service runs.
        assertEquals(AlwaysOnState.UnknownUntilConnected, f.one<Finding.AlwaysOn>().state)
    }

    @Test
    fun `connecting is not protected yet`() {
        val f = SecurityCheck.evaluate(base.copy(vpn = VpnState(VpnPhase.Connecting)))
        assertEquals(Level.Info, f.one<Finding.Tunnel>().level)
        assertFalse(f.one<Finding.Ipv6>().connected)
    }

    @Test
    fun `always-on without lockdown is worth fixing`() {
        val f = SecurityCheck.evaluate(base.copy(lockdown = false))
        assertEquals(AlwaysOnState.OnWithoutLockdown, f.one<Finding.AlwaysOn>().state)
        assertEquals(Level.Warning, f.one<Finding.AlwaysOn>().level)
        assertEquals(AlwaysOnState.Off, SecurityCheck.evaluate(base.copy(alwaysOn = false)).one<Finding.AlwaysOn>().state)
        assertEquals(AlwaysOnState.NotReported, SecurityCheck.evaluate(base.copy(systemFlagsSupported = false)).one<Finding.AlwaysOn>().state)
    }

    @Test
    fun `private dns and custom dns are shown as information`() {
        val p = SecurityCheck.evaluate(base.copy(privateDnsHost = "dns.quad9.net")).one<Finding.Dns>()
        assertEquals(Level.Info, p.level)
        assertEquals("dns.quad9.net", p.privateDnsHost)
        val c = SecurityCheck.evaluate(base.copy(dnsMode = DnsMode.Custom, customDns = listOf("9.9.9.9"))).one<Finding.Dns>()
        assertEquals(listOf("9.9.9.9"), c.custom)
        assertEquals(Level.Info, c.level)
    }

    @Test
    fun `apps around the vpn are a warning`() {
        val f = SecurityCheck.evaluate(base.copy(excludedSelected = 2, excludedApplied = 1)).one<Finding.SplitTunnel>()
        assertEquals(Level.Warning, f.level)
        assertEquals(2, f.selected)
        assertEquals(1, f.applied)
    }

    @Test
    fun `no screen lock is a problem and the app lock cannot be used`() {
        val f = SecurityCheck.evaluate(base.copy(deviceSecure = false, appLock = false, secureScreen = false))
        assertEquals(Level.Bad, f.one<Finding.ScreenLock>().level)
        assertFalse(f.one<Finding.AppLock>().available)
        assertEquals(Level.Info, f.one<Finding.AppLock>().level)
        assertEquals(Level.Info, f.one<Finding.SecureScreen>().level)
        assertEquals(1, SecurityCheck.toFix(f))
    }
}

class AppLockStateTest {
    private var now = 0L
    private var enabled = true
    private fun lock() = AppLockState(enabled = { enabled }, clock = { now }, graceMillis = 30_000)

    @Test
    fun `locked at start when on, open when off`() {
        assertTrue(lock().locked.value)
        enabled = false
        assertFalse(lock().locked.value)
    }

    @Test
    fun `locks again only after the grace period away`() {
        val l = lock()
        l.onAuthenticationStarted()
        l.onAuthenticationFinished(true)
        assertFalse(l.locked.value)
        l.onBackground()
        now = 10_000
        l.onForeground()
        assertFalse(l.locked.value)
        l.onBackground()
        now = 50_000
        l.onForeground()
        assertTrue(l.locked.value)
    }

    @Test
    fun `the pin screen does not count as leaving the app`() {
        val l = lock()
        l.onAuthenticationStarted()
        l.onBackground()
        now = 120_000
        l.onAuthenticationFinished(true)
        l.onForeground()
        assertFalse(l.locked.value)
    }

    @Test
    fun `a cancelled prompt stays locked`() {
        val l = lock()
        l.onAuthenticationStarted()
        l.onAuthenticationFinished(false)
        assertTrue(l.locked.value)
    }

    @Test
    fun `switching on keeps the app open, switching off unlocks`() {
        enabled = false
        val l = lock()
        enabled = true
        l.onEnabledChanged(true)
        assertFalse(l.locked.value)
        val m = lock()
        assertTrue(m.locked.value)
        enabled = false
        m.onEnabledChanged(false)
        assertFalse(m.locked.value)
        // Off: never locks after background.
        m.onBackground()
        now = 999_000
        m.onForeground()
        assertFalse(m.locked.value)
    }
}

class SplitTunnelTest {
    @Test
    fun `never excludes nover itself and drops junk`() {
        val out = SplitTunnel.packagesToExclude(
            setOf("com.bank.app", " net.nover.android ", "net.nover.android", "", "no dots", "1bad.start", "com.bank.app", "org.example_1.x"),
            ownPackage = "net.nover.android",
        )
        assertEquals(listOf("com.bank.app", "org.example_1.x"), out)
    }

    @Test
    fun `caps the number of apps`() {
        val many = (1..500).map { "com.example.app$it" }.toSet()
        assertEquals(SplitTunnel.MAX_APPS, SplitTunnel.packagesToExclude(many, "net.nover.android").size)
    }
}
