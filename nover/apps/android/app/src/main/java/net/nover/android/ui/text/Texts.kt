package net.nover.android.ui.text

import android.content.Context
import android.text.format.DateUtils
import net.nover.android.R
import net.nover.android.core.api.ApiException
import net.nover.android.core.api.ApiNotConfiguredException
import net.nover.android.core.api.BadResponseException
import net.nover.android.core.api.CheckStage
import net.nover.android.core.api.ErrorCodes
import net.nover.android.core.api.NetworkException
import net.nover.android.core.api.NotSignedInException
import net.nover.android.core.servers.ServerCatalog
import net.nover.android.core.text.Formatting
import net.nover.android.core.tunnel.CheckFailure
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.TunnelFailure
import net.nover.android.core.tunnel.VpnError
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** "Denmark · Copenhagen" (or the server id when the API gave no names). */
fun serverLabel(server: ServerRef): String =
    listOf(server.country, server.city).filter(String::isNotBlank).joinToString(" · ").ifEmpty { server.id }

fun flagOrNull(countryCode: String): String? = ServerCatalog.flagEmoji(countryCode)

/** A user-facing message for any failure of an API call. */
fun errorMessage(context: Context, error: Throwable): String = when (error) {
    is ApiException -> apiMessage(context, error.code, error.retryAfterSeconds, error.serverMessage)
    is NetworkException -> context.getString(R.string.error_network)
    is BadResponseException -> context.getString(R.string.error_bad_response)
    is ApiNotConfiguredException -> context.getString(R.string.error_not_configured)
    is NotSignedInException -> context.getString(R.string.error_not_signed_in)
    is TunnelFailure -> vpnErrorText(context, error.error)
    is java.io.IOException -> context.getString(R.string.error_network)
    else -> context.getString(R.string.error_unexpected)
}

fun apiMessage(context: Context, code: String, retryAfterSeconds: Long?, serverMessage: String): String = when (code) {
    ErrorCodes.INVALID_CREDENTIALS -> context.getString(R.string.error_invalid_credentials)
    ErrorCodes.EMAIL_TAKEN -> context.getString(R.string.error_email_taken)
    ErrorCodes.WEAK_PASSWORD -> context.getString(R.string.error_weak_password)
    ErrorCodes.EMAIL_NOT_VERIFIED -> context.getString(R.string.error_email_not_verified)
    ErrorCodes.DEVICE_LIMIT -> context.getString(R.string.error_device_limit)
    ErrorCodes.NO_SUBSCRIPTION -> context.getString(R.string.error_no_subscription)
    ErrorCodes.SERVER_UNAVAILABLE -> context.getString(R.string.error_server_unavailable)
    ErrorCodes.INVALID_CODE -> context.getString(R.string.error_invalid_code)
    ErrorCodes.UNAUTHORIZED -> context.getString(R.string.error_unauthorized)
    ErrorCodes.FORBIDDEN -> context.getString(R.string.error_forbidden)
    ErrorCodes.NOT_FOUND -> context.getString(R.string.error_not_found)
    ErrorCodes.CONFLICT -> context.getString(R.string.error_conflict)
    ErrorCodes.RATE_LIMITED -> if (retryAfterSeconds != null && retryAfterSeconds > 0) {
        context.resources.getQuantityString(R.plurals.error_rate_limited_seconds, retryAfterSeconds.toInt(), retryAfterSeconds.toInt())
    } else {
        context.getString(R.string.error_rate_limited)
    }
    ErrorCodes.BAD_REQUEST -> if (serverMessage.isNotBlank()) {
        context.getString(R.string.error_bad_request_detail, serverMessage)
    } else {
        context.getString(R.string.error_bad_request)
    }
    ErrorCodes.INTERNAL -> context.getString(R.string.error_server)
    else -> context.getString(R.string.error_code, code)
}

fun vpnErrorText(context: Context, error: VpnError): String = when (error) {
    is VpnError.Api -> apiMessage(context, error.code, error.retryAfterSeconds, error.message)
    VpnError.Network -> context.getString(R.string.error_network)
    VpnError.ResolveFailed -> context.getString(R.string.vpn_error_resolve)
    VpnError.PermissionDenied -> context.getString(R.string.vpn_error_permission)
    VpnError.Revoked -> context.getString(R.string.vpn_error_revoked)
    is VpnError.EngineFailed -> context.getString(R.string.vpn_error_engine, error.detail ?: "—")
    VpnError.HandshakeTimeout -> context.getString(R.string.vpn_error_handshake)
    is VpnError.VerificationFailed -> verificationText(context, error.reason)
    VpnError.ConnectionLost -> context.getString(R.string.vpn_error_lost)
    VpnError.InvalidConfig -> context.getString(R.string.vpn_error_config)
    VpnError.NotSignedIn -> context.getString(R.string.error_not_signed_in)
    VpnError.DeviceNotRegistered -> context.getString(R.string.vpn_error_no_device)
    VpnError.NoServer -> context.getString(R.string.vpn_error_no_server)
    VpnError.ApiNotConfigured -> context.getString(R.string.error_not_configured)
}

/** The verification error, followed by where the connection check stopped. */
private fun verificationText(context: Context, reason: CheckFailure?): String {
    val headline = context.getString(R.string.vpn_error_verification)
    val detail = when (reason) {
        null -> return headline
        is CheckFailure.NoAnswer -> context.getString(
            when (reason.stage) {
                CheckStage.Dns -> R.string.vpn_check_dns
                CheckStage.Connect -> R.string.vpn_check_connect
                CheckStage.Tls -> R.string.vpn_check_tls
                CheckStage.Response -> R.string.vpn_check_response
            },
        )
        is CheckFailure.Http -> context.getString(R.string.vpn_check_http, reason.status)
        is CheckFailure.NotNover -> reason.ip?.let { context.getString(R.string.vpn_check_not_nover_ip, it) }
            ?: context.getString(R.string.vpn_check_not_nover)
        CheckFailure.WrongServer -> context.getString(R.string.vpn_check_wrong_server)
        is CheckFailure.Other -> context.getString(R.string.vpn_check_other, reason.kind)
    }
    return "$headline $detail"
}

/** Medium date + short time in the user's locale and zone, or "—". */
fun formatTimestamp(text: String?): String {
    val instant = Formatting.parseInstant(text) ?: return "—"
    return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
        .format(instant)
}

/** Medium date only, or "—". */
fun formatDate(text: String?): String {
    val instant = Formatting.parseInstant(text) ?: return "—"
    return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(instant)
}

/** "5 minutes ago" etc., or "—". */
fun relativeTime(text: String?): String {
    val instant = Formatting.parseInstant(text) ?: return "—"
    return DateUtils.getRelativeTimeSpanString(instant.toEpochMilli(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
}
