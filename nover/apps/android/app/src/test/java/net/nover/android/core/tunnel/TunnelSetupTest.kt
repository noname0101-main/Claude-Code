package net.nover.android.core.tunnel

import net.nover.android.core.api.TunnelConfig
import net.nover.android.core.api.TunnelServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class TunnelSetupTest {
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })

    private fun config(
        serverId: String = "dk-1",
        endpoint: String = "vpn-dk-1.example.net:51820",
        publicKey: String = key,
        addresses: List<String> = listOf("10.64.0.2/32", "fd6e:7672::2/128"),
        dns: List<String> = listOf("10.64.0.1", "fd6e:7672::1"),
        allowedIps: List<String> = listOf("0.0.0.0/0"),
        mtu: Int = 1380,
        keepalive: Int = 25,
        checkUrl: String = "https://api.example.net/v1/check",
    ) = TunnelConfig(TunnelServer(serverId, endpoint, publicKey), addresses, dns, allowedIps, mtu, keepalive, checkUrl)

    private val httpsOnly: (String) -> Boolean = { it.startsWith("https://") }

    @Test
    fun `valid config passes`() {
        assertNull(TunnelSetup.validate(config(), "dk-1", httpsOnly))
    }

    @Test
    fun `invalid configs are rejected with a reason`() {
        assertEquals(ConfigProblem.WRONG_SERVER, TunnelSetup.validate(config(serverId = "se-1"), "dk-1", httpsOnly))
        assertEquals(ConfigProblem.BAD_ENDPOINT, TunnelSetup.validate(config(endpoint = "vpn-dk-1.example.net"), "dk-1", httpsOnly))
        assertEquals(ConfigProblem.BAD_SERVER_KEY, TunnelSetup.validate(config(publicKey = "short"), "dk-1", httpsOnly))
        assertEquals(ConfigProblem.NO_ADDRESSES, TunnelSetup.validate(config(addresses = emptyList()), "dk-1", httpsOnly))
        assertEquals(ConfigProblem.BAD_ADDRESS, TunnelSetup.validate(config(addresses = listOf("10.64.0.2/33")), "dk-1", httpsOnly))
        assertEquals(ConfigProblem.BAD_DNS, TunnelSetup.validate(config(dns = listOf("dns.example.net")), "dk-1", httpsOnly))
        assertEquals(ConfigProblem.BAD_CHECK_URL, TunnelSetup.validate(config(checkUrl = "http://api.example.net/v1/check"), "dk-1", httpsOnly))
    }

    @Test
    fun `routes are always both full-tunnel defaults, whatever allowed_ips says`() {
        val spec = TunnelSetup.interfaceSpec(config(allowedIps = listOf("10.0.0.0/8")), DnsMode.Nover, emptyList())
        assertEquals(listOf(IpPrefix("0.0.0.0", 0), IpPrefix("::", 0)), spec.routes)
        assertEquals(listOf(IpPrefix("10.64.0.2", 32), IpPrefix("fd6e:7672::2", 128)), spec.addresses)
        assertEquals(listOf("10.64.0.1", "fd6e:7672::1"), spec.dnsServers)
        assertEquals(1380, spec.mtu)
    }

    @Test
    fun `custom dns replaces the config's servers only when usable`() {
        val custom = TunnelSetup.interfaceSpec(config(), DnsMode.Custom, listOf(" 9.9.9.9 ", "bogus", "9.9.9.9"))
        assertEquals(listOf("9.9.9.9"), custom.dnsServers)
        val noneUsable = TunnelSetup.interfaceSpec(config(), DnsMode.Custom, listOf("bogus"))
        assertEquals(listOf("10.64.0.1", "fd6e:7672::1"), noneUsable.dnsServers)
        val novMode = TunnelSetup.interfaceSpec(config(), DnsMode.Nover, listOf("9.9.9.9"))
        assertEquals(listOf("10.64.0.1", "fd6e:7672::1"), novMode.dnsServers)
    }

    @Test
    fun `mtu and keepalive fall back to safe defaults`() {
        assertEquals(1280, TunnelSetup.mtu(config(mtu = 0)))
        assertEquals(1280, TunnelSetup.mtu(config(mtu = 576)))
        assertEquals(1280, TunnelSetup.mtu(config(mtu = 65535)))
        assertEquals(1420, TunnelSetup.mtu(config(mtu = 1420)))
        assertEquals(25, TunnelSetup.keepalive(config(keepalive = 0)))
        assertEquals(15, TunnelSetup.keepalive(config(keepalive = 15)))
    }

    @Test
    fun `prefix parsing`() {
        assertEquals(IpPrefix("10.64.0.2", 32), TunnelSetup.parsePrefix("10.64.0.2"))
        assertEquals(IpPrefix("fd6e::2", 64), TunnelSetup.parsePrefix(" fd6e::2/64 "))
        assertTrue(TunnelSetup.parsePrefix("fd6e::2/64")!!.isIpv6)
        assertNull(TunnelSetup.parsePrefix("10.64.0.2/"))
        assertNull(TunnelSetup.parsePrefix("fd6e::2/129"))
        assertNull(TunnelSetup.parsePrefix("host/24"))
    }

    @Test
    fun `keys are 32 bytes of standard base64`() {
        assertTrue(TunnelSetup.isValidKey(key))
        assertFalse(TunnelSetup.isValidKey(Base64.getEncoder().encodeToString(ByteArray(31))))
        assertFalse(TunnelSetup.isValidKey(Base64.getUrlEncoder().encodeToString(ByteArray(32) { 0xFB.toByte() })))
        assertFalse(TunnelSetup.isValidKey(""))
    }

    @Test
    fun `engine config json matches mobile go and never prints the private key`() {
        val cfg = EngineConfig("PRIVATE", "SERVERKEY", "192.0.2.1:51820", 1380, 25)
        assertEquals(
            """{"private_key":"PRIVATE","server_public_key":"SERVERKEY","endpoint":"192.0.2.1:51820","mtu":1380,"keepalive":25}""",
            cfg.toJson(),
        )
        assertFalse(cfg.toString().contains("PRIVATE"))
    }
}
