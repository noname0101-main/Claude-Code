package net.nover.android.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class IpLiteralsTest {
    @Test
    fun ipv4() {
        assertTrue(IpLiterals.isIpv4("0.0.0.0"))
        assertTrue(IpLiterals.isIpv4("255.255.255.255"))
        assertFalse(IpLiterals.isIpv4("256.0.0.1"))
        assertFalse(IpLiterals.isIpv4("1.2.3"))
        assertFalse(IpLiterals.isIpv4("01.2.3.4"))
        assertFalse(IpLiterals.isIpv4("1.2.3.4 "))
        assertFalse(IpLiterals.isIpv4("a.b.c.d"))
        assertFalse(IpLiterals.isIpv4("１.2.3.4")) // full-width digit
    }

    @Test
    fun ipv6() {
        assertTrue(IpLiterals.isIpv6("::"))
        assertTrue(IpLiterals.isIpv6("::1"))
        assertTrue(IpLiterals.isIpv6("2001:db8::1"))
        assertTrue(IpLiterals.isIpv6("fd6e:7672:0:0:0:0:0:2"))
        assertTrue(IpLiterals.isIpv6("::ffff:192.0.2.1"))
        assertFalse(IpLiterals.isIpv6("2001:db8::1::2"))
        assertFalse(IpLiterals.isIpv6("1:2:3:4:5:6:7:8:9"))
        assertFalse(IpLiterals.isIpv6("12345::1"))
        assertFalse(IpLiterals.isIpv6("fe80::1%wlan0"))
        assertFalse(IpLiterals.isIpv6("example.com"))
    }

    @Test
    fun `private and loopback ranges`() {
        listOf("127.0.0.1", "10.0.2.2", "172.16.0.1", "172.31.255.255", "192.168.1.10", "::1", "fd00::1", "fc00::5")
            .forEach { assertTrue(it, IpLiterals.isLoopbackOrPrivate(it)) }
        listOf("8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.0.1", "2001:db8::1", "fe80::1", "api.example.com")
            .forEach { assertFalse(it, IpLiterals.isLoopbackOrPrivate(it)) }
    }
}

class EndpointsTest {
    @Test
    fun `parses host, IPv4 and bracketed IPv6 endpoints`() {
        assertEquals(HostPort("vpn.example.net", 51820), Endpoints.parse("vpn.example.net:51820"))
        assertEquals(HostPort("192.0.2.10", 443), Endpoints.parse(" 192.0.2.10:443 "))
        assertEquals(HostPort("2001:db8::1", 51820), Endpoints.parse("[2001:db8::1]:51820"))
        assertTrue(Endpoints.parse("192.0.2.10:443")!!.isLiteral)
        assertFalse(Endpoints.parse("vpn.example.net:1")!!.isLiteral)
    }

    @Test
    fun `rejects malformed endpoints`() {
        listOf(
            "", "vpn.example.net", "vpn.example.net:", ":51820", "vpn.example.net:0", "vpn.example.net:65536",
            "vpn.example.net:+80", "2001:db8::1:51820", "[2001:db8::1]51820", "[nothex]:1", "vpn example.net:1",
            "-bad.example:1", "300.1.1.1:1",
        ).forEach { assertNull(it, Endpoints.parse(it)) }
    }

    @Test
    fun `formats endpoints for the engine`() {
        assertEquals("192.0.2.1:51820", Endpoints.format("192.0.2.1", 51820))
        assertEquals("[2001:db8::1]:51820", Endpoints.format("2001:db8::1", 51820))
    }

    @Test
    fun `prefers IPv4 from a DNS answer`() {
        val v6 = InetAddress.getByName("2001:db8::1")
        val v4 = InetAddress.getByName("192.0.2.1")
        assertEquals(v4, Endpoints.choose(listOf(v6, v4)))
        assertEquals(v6, Endpoints.choose(listOf(v6)))
        assertNull(Endpoints.choose(emptyList()))
        assertEquals("2001:db8:0:0:0:0:0:1", Endpoints.ipText(v6))
    }
}

class ApiUrlPolicyTest {
    private fun root(input: String, debug: Boolean = false): String? =
        (ApiUrlPolicy.normalizeBaseUrl(input, debug) as? ApiUrlPolicy.Result.Valid)?.root?.toString()

    private fun problem(input: String, debug: Boolean = false): ApiUrlPolicy.Problem? =
        (ApiUrlPolicy.normalizeBaseUrl(input, debug) as? ApiUrlPolicy.Result.Invalid)?.problem

    @Test
    fun `normalises the base url and strips a trailing v1`() {
        assertEquals("https://api.example.net/", root("https://api.example.net"))
        assertEquals("https://api.example.net/", root(" https://api.example.net/v1/ "))
        assertEquals("https://example.net/nover", root("https://example.net/nover/v1"))
        assertEquals("https://example.net:8443/", root("https://example.net:8443/"))
    }

    @Test
    fun `release builds require https`() {
        assertEquals(ApiUrlPolicy.Problem.NOT_HTTPS, problem("http://10.0.2.2:8080"))
        assertEquals(ApiUrlPolicy.Problem.NOT_HTTPS, problem("http://api.example.net"))
    }

    @Test
    fun `debug builds allow http only for local and private hosts`() {
        assertEquals("http://10.0.2.2:8080/", root("http://10.0.2.2:8080", debug = true))
        assertEquals("http://localhost:8080/", root("http://localhost:8080/v1", debug = true))
        assertEquals("http://192.168.1.20/", root("http://192.168.1.20", debug = true))
        assertEquals("http://[::1]:8080/", root("http://[::1]:8080", debug = true))
        assertEquals(ApiUrlPolicy.Problem.CLEARTEXT_HOST_NOT_ALLOWED, problem("http://api.example.net", debug = true))
        assertEquals(ApiUrlPolicy.Problem.CLEARTEXT_HOST_NOT_ALLOWED, problem("http://8.8.8.8", debug = true))
    }

    @Test
    fun `rejects credentials, queries and garbage`() {
        assertEquals(ApiUrlPolicy.Problem.EMPTY, problem("  "))
        assertEquals(ApiUrlPolicy.Problem.MALFORMED, problem("api.example.net"))
        assertEquals(ApiUrlPolicy.Problem.MALFORMED, problem("ftp://api.example.net"))
        assertEquals(ApiUrlPolicy.Problem.HAS_CREDENTIALS, problem("https://user:pw@api.example.net"))
        assertEquals(ApiUrlPolicy.Problem.HAS_QUERY, problem("https://api.example.net/?x=1"))
    }

    @Test
    fun `check url policy`() {
        assertTrue(ApiUrlPolicy.isAllowedCheckUrl("https://api.example.net/v1/check", allowDevCleartext = false))
        assertFalse(ApiUrlPolicy.isAllowedCheckUrl("http://api.example.net/v1/check", allowDevCleartext = false))
        assertFalse(ApiUrlPolicy.isAllowedCheckUrl("http://api.example.net/v1/check", allowDevCleartext = true))
        assertTrue(ApiUrlPolicy.isAllowedCheckUrl("http://10.0.2.2:8080/v1/check", allowDevCleartext = true))
        assertFalse(ApiUrlPolicy.isAllowedCheckUrl("", allowDevCleartext = true))
    }
}
