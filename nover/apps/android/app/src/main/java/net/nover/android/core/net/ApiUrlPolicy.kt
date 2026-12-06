package net.nover.android.core.net

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Which API and check URLs the app accepts.
 *
 * HTTPS is always required, except that a debug build may use plain HTTP
 * for loopback / private development hosts (localhost, 10.0.2.2, 192.168.x.x
 * …) that the developer typed in themselves (docs/API.md).
 */
object ApiUrlPolicy {
    enum class Problem { EMPTY, MALFORMED, NOT_HTTPS, CLEARTEXT_HOST_NOT_ALLOWED, HAS_CREDENTIALS, HAS_QUERY }

    sealed interface Result {
        /** [root] is the URL the client appends "v1/…" to (no trailing "/v1"). */
        data class Valid(val root: HttpUrl) : Result
        data class Invalid(val problem: Problem) : Result
    }

    /**
     * Normalises a base URL as configured ("https://api.example.net",
     * "https://api.example.net/v1/", "https://example.net/nover/v1").
     */
    fun normalizeBaseUrl(input: String, allowDevCleartext: Boolean): Result {
        val text = input.trim()
        if (text.isEmpty()) return Result.Invalid(Problem.EMPTY)
        val url = text.toHttpUrlOrNull() ?: return Result.Invalid(Problem.MALFORMED)
        checkUrl(url, allowDevCleartext)?.let { return Result.Invalid(it) }
        if (url.query != null || url.fragment != null) return Result.Invalid(Problem.HAS_QUERY)
        val segments = url.pathSegments.filter { it.isNotEmpty() }.toMutableList()
        if (segments.lastOrNull() == "v1") segments.removeAt(segments.lastIndex)
        val root = url.newBuilder().encodedPath("/").apply {
            segments.forEach { addPathSegment(it) }
        }.build()
        return Result.Valid(root)
    }

    /** Whether the check_url of a tunnel config may be requested. */
    fun isAllowedCheckUrl(input: String, allowDevCleartext: Boolean): Boolean {
        val url = input.trim().toHttpUrlOrNull() ?: return false
        return checkUrl(url, allowDevCleartext) == null
    }

    /** Hosts that may be reached over plain HTTP in debug builds. */
    fun isDevCleartextHost(host: String): Boolean {
        val h = host.lowercase().removePrefix("[").removeSuffix("]")
        return h == "localhost" || IpLiterals.isLoopbackOrPrivate(h)
    }

    private fun checkUrl(url: HttpUrl, allowDevCleartext: Boolean): Problem? {
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return Problem.HAS_CREDENTIALS
        return when (url.scheme) {
            "https" -> null
            "http" -> when {
                !allowDevCleartext -> Problem.NOT_HTTPS
                !isDevCleartextHost(url.host) -> Problem.CLEARTEXT_HOST_NOT_ALLOWED
                else -> null
            }
            else -> Problem.MALFORMED
        }
    }
}
