package net.nover.android.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** JSON settings shared by the API client and the engine status parser. */
val NoverJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
    encodeDefaults = true
}

// Objects of docs/API.md ("Objects"). Unknown fields are ignored so that the
// server can add fields without breaking older apps.

@Serializable
data class User(
    val id: String,
    val email: String,
    @SerialName("email_verified") val emailVerified: Boolean = false,
    val role: String = "user",
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class Session(
    val token: String,
    @SerialName("expires_at") val expiresAt: String? = null,
) {
    override fun toString(): String = "Session(token=<redacted>, expiresAt=$expiresAt)"
}

@Serializable
data class AuthResponse(val user: User, val session: Session)

@Serializable
data class SessionInfo(
    val id: String,
    @SerialName("client_name") val clientName: String = "",
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_used_at") val lastUsedAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    val current: Boolean = false,
)

@Serializable
data class SessionsResponse(val sessions: List<SessionInfo> = emptyList())

@Serializable
data class Plan(val id: String, val name: String)

@Serializable
data class Subscription(
    val status: String = STATUS_NONE,
    val plan: Plan? = null,
    @SerialName("current_period_end") val currentPeriodEnd: String? = null,
) {
    val isActive: Boolean get() = status == STATUS_ACTIVE

    companion object {
        const val STATUS_ACTIVE = "active"
        const val STATUS_EXPIRED = "expired"
        const val STATUS_CANCELED = "canceled"
        const val STATUS_NONE = "none"
    }
}

@Serializable
data class Limits(@SerialName("max_devices") val maxDevices: Int? = null)

@Serializable
data class Account(
    val user: User,
    val subscription: Subscription = Subscription(),
    val limits: Limits = Limits(),
    val devices: Int? = null,
)

@Serializable
data class Device(
    val id: String,
    val name: String = "",
    val platform: String = "",
    @SerialName("public_key") val publicKey: String = "",
    val ipv4: String? = null,
    val ipv6: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class DevicesResponse(val devices: List<Device> = emptyList())

@Serializable
data class Server(
    val id: String,
    @SerialName("country_code") val countryCode: String = "",
    val country: String = "",
    val city: String = "",
    val status: String = STATUS_OFFLINE,
    /** 0–100, or null when the node has not reported. */
    val load: Int? = null,
    val recommended: Boolean = false,
    val favorite: Boolean = false,
    val endpoint: String = "",
    @SerialName("public_key") val publicKey: String = "",
    /** Map position entered by an administrator; null when none was entered (never guessed). */
    val latitude: Double? = null,
    val longitude: Double? = null,
) {
    val isOnline: Boolean get() = status == STATUS_ONLINE

    companion object {
        const val STATUS_ONLINE = "online"
        const val STATUS_OFFLINE = "offline"
        const val STATUS_MAINTENANCE = "maintenance"
    }
}

@Serializable
data class ServersResponse(
    val servers: List<Server> = emptyList(),
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class TunnelServer(
    val id: String,
    val endpoint: String,
    @SerialName("public_key") val publicKey: String,
)

@Serializable
data class TunnelConfig(
    val server: TunnelServer,
    val addresses: List<String> = emptyList(),
    val dns: List<String> = emptyList(),
    @SerialName("allowed_ips") val allowedIps: List<String> = emptyList(),
    val mtu: Int = 0,
    val keepalive: Int = 0,
    @SerialName("check_url") val checkUrl: String = "",
)

@Serializable
data class ConnectionCheck(
    val ip: String? = null,
    val nover: Boolean = false,
    @SerialName("server_id") val serverId: String? = null,
)

@Serializable
data class ErrorEnvelope(val error: ErrorBody? = null)

@Serializable
data class ErrorBody(val code: String = "", val message: String = "")

// Request bodies.

@Serializable
data class CredentialsRequest(
    val email: String,
    val password: String,
    @SerialName("client_name") val clientName: String,
) {
    override fun toString(): String = "CredentialsRequest(email=<redacted>, password=<redacted>)"
}

@Serializable
data class EmailRequest(val email: String)

@Serializable
data class ResetConfirmRequest(
    val email: String,
    val code: String,
    @SerialName("new_password") val newPassword: String,
) {
    override fun toString(): String = "ResetConfirmRequest(<redacted>)"
}

@Serializable
data class CodeRequest(val code: String)

@Serializable
data class ChangePasswordRequest(
    @SerialName("current_password") val currentPassword: String,
    @SerialName("new_password") val newPassword: String,
) {
    override fun toString(): String = "ChangePasswordRequest(<redacted>)"
}

@Serializable
data class PasswordRequest(val password: String) {
    override fun toString(): String = "PasswordRequest(<redacted>)"
}

@Serializable
data class NewDeviceRequest(
    val name: String,
    val platform: String,
    @SerialName("public_key") val publicKey: String,
)
