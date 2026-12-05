package net.nover.android.data.api

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import net.nover.android.core.api.Account
import net.nover.android.core.api.ApiException
import net.nover.android.core.api.ApiNotConfiguredException
import net.nover.android.core.api.AuthResponse
import net.nover.android.core.api.BadResponseException
import net.nover.android.core.api.ChangePasswordRequest
import net.nover.android.core.api.CheckRequestException
import net.nover.android.core.api.CheckStage
import net.nover.android.core.api.CodeRequest
import net.nover.android.core.api.ConnectionCheck
import net.nover.android.core.api.CredentialsRequest
import net.nover.android.core.api.Device
import net.nover.android.core.api.DevicesResponse
import net.nover.android.core.api.EmailRequest
import net.nover.android.core.api.ErrorCodes
import net.nover.android.core.api.ErrorEnvelope
import net.nover.android.core.api.NetworkException
import net.nover.android.core.api.NewDeviceRequest
import net.nover.android.core.api.NotSignedInException
import net.nover.android.core.api.NoverJson
import net.nover.android.core.api.PasswordRequest
import net.nover.android.core.api.ResetConfirmRequest
import net.nover.android.core.api.ServersResponse
import net.nover.android.core.api.SessionInfo
import net.nover.android.core.api.SessionsResponse
import net.nover.android.core.api.TunnelConfig
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import kotlin.coroutines.resumeWithException

/** Marks a request that needs the session token (see AuthInterceptor). */
object Authenticated

/**
 * The NOVER REST API (docs/API.md). Every call throws [ApiException] for
 * error responses, [NetworkException] when no answer arrived,
 * [BadResponseException] for unreadable answers.
 */
class NoverApi(
    private val client: OkHttpClient,
    private val baseUrl: () -> HttpUrl?,
    private val hasSession: () -> Boolean,
    private val json: Json = NoverJson,
    /**
     * Where calls run. Android forbids network I/O on the main thread, and
     * reading a body to its end, or closing a connection the pool does not
     * keep, is network I/O.
     */
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    // Public

    suspend fun register(email: String, password: String, clientName: String): AuthResponse =
        call("POST", listOf("auth", "register"), CredentialsRequest(email, password, clientName), CredentialsRequest.serializer(), AuthResponse.serializer(), auth = false)

    suspend fun login(email: String, password: String, clientName: String): AuthResponse =
        call("POST", listOf("auth", "login"), CredentialsRequest(email, password, clientName), CredentialsRequest.serializer(), AuthResponse.serializer(), auth = false)

    suspend fun requestPasswordReset(email: String) {
        send("POST", listOf("auth", "password-reset", "request"), EmailRequest(email), EmailRequest.serializer(), auth = false)
    }

    suspend fun confirmPasswordReset(email: String, code: String, newPassword: String) {
        send("POST", listOf("auth", "password-reset", "confirm"), ResetConfirmRequest(email, code, newPassword), ResetConfirmRequest.serializer(), auth = false)
    }

    // Account

    suspend fun logout() {
        send<Unit>("POST", listOf("auth", "logout"), null, null, auth = true)
    }

    suspend fun account(): Account = get(listOf("account"), Account.serializer())

    suspend fun requestEmailVerification() {
        send<Unit>("POST", listOf("account", "verify-email", "request"), null, null, auth = true)
    }

    suspend fun confirmEmailVerification(code: String) {
        send("POST", listOf("account", "verify-email", "confirm"), CodeRequest(code), CodeRequest.serializer(), auth = true)
    }

    suspend fun changePassword(currentPassword: String, newPassword: String) {
        send("POST", listOf("account", "password"), ChangePasswordRequest(currentPassword, newPassword), ChangePasswordRequest.serializer(), auth = true)
    }

    suspend fun deleteAccount(password: String) {
        send("DELETE", listOf("account"), PasswordRequest(password), PasswordRequest.serializer(), auth = true)
    }

    suspend fun sessions(): List<SessionInfo> = get(listOf("account", "sessions"), SessionsResponse.serializer()).sessions

    suspend fun revokeSession(id: String) {
        send<Unit>("DELETE", listOf("account", "sessions", id), null, null, auth = true)
    }

    // Devices

    suspend fun devices(): List<Device> = get(listOf("devices"), DevicesResponse.serializer()).devices

    suspend fun registerDevice(name: String, platform: String, publicKey: String): Device =
        call("POST", listOf("devices"), NewDeviceRequest(name, platform, publicKey), NewDeviceRequest.serializer(), Device.serializer(), auth = true)

    suspend fun deleteDevice(id: String) {
        send<Unit>("DELETE", listOf("devices", id), null, null, auth = true)
    }

    suspend fun deviceConfig(deviceId: String, serverId: String): TunnelConfig =
        get(listOf("devices", deviceId, "config"), TunnelConfig.serializer(), query = mapOf("server_id" to serverId))

    // Servers

    suspend fun servers(): ServersResponse = get(listOf("servers"), ServersResponse.serializer())

    suspend fun setFavorite(serverId: String, favorite: Boolean) {
        send<Unit>(if (favorite) "PUT" else "DELETE", listOf("servers", serverId, "favorite"), null, null, auth = true)
    }

    /**
     * `GET check_url` with [checkClient] (no auth, no pooled connections).
     * A request that gets no HTTP answer throws [CheckRequestException] with
     * the step it stopped at (DNS, connect, TLS or waiting for the answer).
     */
    suspend fun connectionCheck(checkClient: OkHttpClient, checkUrl: String): ConnectionCheck {
        val url = checkUrl.toHttpUrlOrNull() ?: throw BadResponseException("bad check_url")
        val request = Request.Builder().url(url).header("Accept", "application/json").header("Cache-Control", "no-store").get().build()
        val stage = CheckStageListener()
        val text = try {
            execute(checkClient.newBuilder().eventListener(stage).build(), request)
        } catch (e: NetworkException) {
            val at = stage.stage ?: throw e
            throw CheckRequestException(at, e.cause as? IOException ?: e)
        } ?: throw BadResponseException("empty check response")
        return decode(ConnectionCheck.serializer(), text)
    }

    // Plumbing

    private suspend fun <T> get(path: List<String>, response: KSerializer<T>, query: Map<String, String> = emptyMap()): T {
        val text = request("GET", path, query, null, auth = true) ?: throw BadResponseException("empty body")
        return decode(response, text)
    }

    private suspend fun <B, T> call(method: String, path: List<String>, body: B, bodySerializer: KSerializer<B>, response: KSerializer<T>, auth: Boolean): T {
        val text = request(method, path, emptyMap(), json.encodeToString(bodySerializer, body), auth)
            ?: throw BadResponseException("empty body")
        return decode(response, text)
    }

    private suspend fun <B> send(method: String, path: List<String>, body: B?, bodySerializer: KSerializer<B>?, auth: Boolean) {
        val encoded = if (body != null && bodySerializer != null) json.encodeToString(bodySerializer, body) else null
        request(method, path, emptyMap(), encoded, auth)
    }

    private suspend fun request(method: String, path: List<String>, query: Map<String, String>, jsonBody: String?, auth: Boolean): String? {
        val root = baseUrl() ?: throw ApiNotConfiguredException()
        if (auth && !hasSession()) throw NotSignedInException()
        val url = root.newBuilder().addPathSegment("v1").apply {
            path.forEach { addPathSegment(it) }
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val body: RequestBody? = when {
            jsonBody != null -> jsonBody.toRequestBody(JSON)
            method == "POST" || method == "PUT" -> ByteArray(0).toRequestBody(null)
            else -> null
        }
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .method(method, body)
            .apply { if (auth) tag(Authenticated::class.java, Authenticated) }
            .build()
        return execute(client, request)
    }

    private suspend fun execute(client: OkHttpClient, request: Request): String? = withContext(io) {
        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            throw if (e is NetworkException) e else NetworkException(e)
        }
        response.use {
            val text = try {
                it.body?.let(::readCapped)
            } catch (e: IOException) {
                throw NetworkException(e)
            }
            if (!it.isSuccessful) throw toApiException(it, text)
            text?.takeIf(String::isNotBlank)
        }
    }

    private fun toApiException(response: Response, text: String?): ApiException {
        val body = text?.let {
            try {
                json.decodeFromString(ErrorEnvelope.serializer(), it).error
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        val code = body?.code?.takeIf(String::isNotBlank) ?: when (response.code) {
            400 -> ErrorCodes.BAD_REQUEST
            401 -> ErrorCodes.UNAUTHORIZED
            403 -> ErrorCodes.FORBIDDEN
            404 -> ErrorCodes.NOT_FOUND
            409 -> ErrorCodes.CONFLICT
            429 -> ErrorCodes.RATE_LIMITED
            in 500..599 -> ErrorCodes.INTERNAL
            else -> "http_${response.code}"
        }
        return ApiException(response.code, code, body?.message.orEmpty(), parseRetryAfter(response.header("Retry-After")))
    }

    private fun <T> decode(serializer: KSerializer<T>, text: String): T = try {
        json.decodeFromString(serializer, text)
    } catch (e: SerializationException) {
        throw BadResponseException("unexpected response", e)
    } catch (e: IllegalArgumentException) {
        throw BadResponseException("unexpected response", e)
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /** Responses are at most 64 KiB (docs/API.md); refuse anything far larger. */
        private const val MAX_BODY_BYTES = 1L shl 20

        fun parseRetryAfter(value: String?): Long? = value?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

        private fun readCapped(body: ResponseBody): String {
            val source = body.source()
            if (source.request(MAX_BODY_BYTES + 1)) throw IOException("response too large")
            return source.buffer.readUtf8()
        }
    }
}

/** Suspends until the call completes; cancels the call when the coroutine is cancelled. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, value, _ -> value.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
    })
    cont.invokeOnCancellation {
        try {
            cancel()
        } catch (_: Throwable) {
        }
    }
}

/** Records the last step a connection check request started. */
private class CheckStageListener : EventListener() {
    @Volatile
    var stage: CheckStage? = null
        private set

    override fun dnsStart(call: Call, domainName: String) {
        stage = CheckStage.Dns
    }

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        stage = CheckStage.Connect
    }

    override fun secureConnectStart(call: Call) {
        stage = CheckStage.Tls
    }

    override fun requestHeadersStart(call: Call) {
        stage = CheckStage.Response
    }
}
