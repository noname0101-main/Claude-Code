package net.nover.android.core.api

import java.io.IOException

/** Machine codes of docs/API.md ("Errors"). */
object ErrorCodes {
    const val BAD_REQUEST = "bad_request"
    const val INVALID_CREDENTIALS = "invalid_credentials"
    const val UNAUTHORIZED = "unauthorized"
    const val FORBIDDEN = "forbidden"
    const val NOT_FOUND = "not_found"
    const val CONFLICT = "conflict"
    const val RATE_LIMITED = "rate_limited"
    const val WEAK_PASSWORD = "weak_password"
    const val EMAIL_TAKEN = "email_taken"
    const val EMAIL_NOT_VERIFIED = "email_not_verified"
    const val DEVICE_LIMIT = "device_limit"
    const val NO_SUBSCRIPTION = "no_subscription"
    const val SERVER_UNAVAILABLE = "server_unavailable"
    const val INVALID_CODE = "invalid_code"
    const val INTERNAL = "internal"
}

/** The server answered with an error status. */
class ApiException(
    val status: Int,
    val code: String,
    val serverMessage: String,
    /** Seconds from `Retry-After`, when the server sent one. */
    val retryAfterSeconds: Long? = null,
) : Exception("HTTP $status ($code)") {
    val isUnauthorized: Boolean get() = status == 401 || code == ErrorCodes.UNAUTHORIZED
}

/** The request never got an HTTP answer (offline, DNS, TLS, timeout). */
class NetworkException(cause: IOException) : IOException("network error: ${cause.javaClass.simpleName}", cause)

/** How far the connection check request got: the last step it started. */
enum class CheckStage { Dns, Connect, Tls, Response }

/**
 * The connection check request failed at [stage] without an HTTP answer.
 * It shows where traffic through a new tunnel stops.
 */
class CheckRequestException(val stage: CheckStage, cause: IOException) :
    IOException("connection check failed at ${stage.name}: ${cause.javaClass.simpleName}", cause)

/** The server answered 2xx but the body was not what docs/API.md describes. */
class BadResponseException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** No API base URL is configured (development build). */
class ApiNotConfiguredException : IllegalStateException("no NOVER API configured")

/** An authenticated call was attempted without a session. */
class NotSignedInException : IllegalStateException("not signed in")
