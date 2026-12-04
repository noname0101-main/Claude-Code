package net.nover.android.engine

import android.os.ParcelFileDescriptor
import net.nover.android.core.tunnel.EngineStatus
import net.nover.engine.mobile.Mobile
import net.nover.engine.mobile.Protector
import net.nover.engine.mobile.Tunnel

/** [NoverEngine] backed by the gomobile binding of mobile/mobile.go. */
class GoEngine : NoverEngine {
    override fun generateKeyPair(): DeviceKeyPair {
        // The gomobile KeyPair's toString() prints both keys: only read the fields.
        val kp = Mobile.generateKeyPair()
        return DeviceKeyPair(privateKey = kp.privateKey, publicKey = kp.publicKey)
    }

    override fun publicKeyOf(privateKey: String): String = Mobile.publicKeyOf(privateKey)

    override fun probeRtt(privateKey: String, serverPublicKey: String, endpoint: String, timeoutMs: Int): Int =
        Mobile.probeRTT(privateKey, serverPublicKey, endpoint, timeoutMs.toLong()).toInt()

    override fun start(tunFd: Int, configJson: String, protect: (Int) -> Boolean): RunningTunnel {
        val tunnel = try {
            Mobile.start(tunFd.toLong(), configJson, Protector { fd -> protect(fd.toInt()) })
        } catch (e: Exception) {
            val reason = EngineErrors.reason(e.message)
            // mobile.Start only takes ownership of the fd once tunnel.FromFD
            // ran; errors before that leave it open, so close it here.
            if (EngineErrors.failedBeforeFdTaken(e.message)) closeFd(tunFd)
            throw EngineStartException(reason)
        }
        return GoTunnel(tunnel)
    }

    private fun closeFd(fd: Int) {
        try {
            ParcelFileDescriptor.adoptFd(fd).close()
        } catch (_: Exception) {
        }
    }
}

private class GoTunnel(private val tunnel: Tunnel) : RunningTunnel {
    override fun status(): EngineStatus = EngineStatus.parse(tunnel.status())
    override fun networkChanged() = tunnel.networkChanged()
    override fun stop() = tunnel.stop()
}

/** Interpretation of mobile.Start's error messages (see mobile/mobile.go). */
object EngineErrors {
    /** Prefixes of the errors Start returns before it takes the tun fd. */
    private val beforeFd = listOf("config:", "private key:", "server key:", "endpoint must be ip:port", "protector required")

    fun failedBeforeFdTaken(message: String?): Boolean =
        message != null && beforeFd.any { message.startsWith(it) }

    /** A short category for the UI; never the whole message. */
    fun reason(message: String?): String {
        val m = message ?: return "unknown"
        beforeFd.firstOrNull { m.startsWith(it) }?.let { return it.trimEnd(':') }
        return when {
            m.contains("protect", ignoreCase = true) -> "protect failed"
            m.contains("tun", ignoreCase = true) -> "tun device"
            else -> "start failed"
        }
    }
}
