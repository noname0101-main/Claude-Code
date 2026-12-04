package net.nover.android.engine

import net.nover.android.core.tunnel.EngineTunnel

/** A device key pair in standard base64. Never log it. */
class DeviceKeyPair(val privateKey: String, val publicKey: String) {
    override fun toString(): String = "DeviceKeyPair(publicKey=$publicKey, privateKey=<redacted>)"
}

fun interface KeyPairGenerator {
    fun generateKeyPair(): DeviceKeyPair
}

fun interface LatencyProber {
    /**
     * One authenticated NOVER handshake to [endpoint] ("ip:port"); returns
     * the round-trip time in milliseconds. Only valid while the VPN is down
     * (the probe socket is not protected). Throws on timeout / failure.
     */
    fun probeRtt(privateKey: String, serverPublicKey: String, endpoint: String, timeoutMs: Int): Int
}

/** The engine could not start; [reason] is a short, secret-free category. */
class EngineStartException(val reason: String) : Exception("engine start failed: $reason")

/** The NOVER engine (Go, built with gomobile into nover-engine.aar). */
interface NoverEngine : KeyPairGenerator, LatencyProber {
    /**
     * Starts the engine on [tunFd]; the engine takes ownership of the fd and
     * closes it on stop (and on most start failures; see GoEngine).
     * [protect] must exclude a socket from the VPN (VpnService.protect).
     */
    fun start(tunFd: Int, configJson: String, protect: (Int) -> Boolean): RunningTunnel

    fun publicKeyOf(privateKey: String): String
}

/** A running engine tunnel. */
interface RunningTunnel : EngineTunnel {
    fun stop()
}
