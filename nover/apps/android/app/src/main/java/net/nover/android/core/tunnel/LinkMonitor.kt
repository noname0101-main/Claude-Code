package net.nover.android.core.tunnel

/** What a status sample means for a verified connection. */
enum class LinkEvent {
    /** Nothing to change. */
    None,

    /** The engine has reported "not connected" for longer than the grace period: go to Reconnecting. */
    Lost,

    /** The engine reports a session again after [Lost]: verify, then back to Connected. */
    Restored,

    /** Reconnecting for longer than the give-up period: go to Error. */
    GiveUp,
}

/**
 * Reconnect timing for an established connection: if the engine reports
 * "not connected" for more than [graceMs] (30 s) the state becomes
 * Reconnecting; after [giveUpMs] (2 min) in Reconnecting it becomes Error.
 * Feed it one sample per status poll; times are from a monotonic clock.
 */
class LinkMonitor(
    private val graceMs: Long = 30_000,
    private val giveUpMs: Long = 120_000,
) {
    private var lostSince: Long? = null
    private var reconnectingSince: Long? = null

    val isReconnecting: Boolean get() = reconnectingSince != null

    fun sample(nowMs: Long, connected: Boolean): LinkEvent {
        if (connected) {
            val wasReconnecting = reconnectingSince != null
            lostSince = null
            reconnectingSince = null
            return if (wasReconnecting) LinkEvent.Restored else LinkEvent.None
        }
        val since = lostSince ?: nowMs.also { lostSince = it }
        val reconnecting = reconnectingSince
        return when {
            reconnecting == null && nowMs - since > graceMs -> {
                reconnectingSince = nowMs
                LinkEvent.Lost
            }
            reconnecting != null && nowMs - reconnecting >= giveUpMs -> LinkEvent.GiveUp
            else -> LinkEvent.None
        }
    }
}
