package net.nover.android.data.api

import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.util.concurrent.TimeUnit

/**
 * Adds `Authorization: Bearer <token>` to requests tagged [Authenticated].
 * A 401 to such a request means the session is gone: [onUnauthorized] gets
 * the token that failed, so a stale request cannot sign out a newer session.
 */
class AuthInterceptor(
    private val token: () -> String?,
    private val onUnauthorized: (failedToken: String) -> Unit,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.tag(Authenticated::class.java) == null) return chain.proceed(request)
        val t = token() ?: return chain.proceed(request)
        val response = chain.proceed(request.newBuilder().header("Authorization", "Bearer $t").build())
        if (response.code == 401) onUnauthorized(t)
        return response
    }
}

private class UserAgentInterceptor(private val userAgent: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response =
        chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
}

/**
 * HTTP clients. TLS uses the platform's normal certificate validation (no
 * custom trust managers, no pinning bypass). Redirects are not followed, so
 * the bearer token is never forwarded anywhere else.
 */
object HttpClients {
    fun api(auth: AuthInterceptor, userAgent: String): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(UserAgentInterceptor(userAgent))
        .addInterceptor(auth)
        .build()

    /**
     * For the connection check: no pooled connections (a connection opened
     * before the tunnel existed would bypass it), no automatic retries, no
     * credentials.
     */
    fun check(userAgent: String): OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(UserAgentInterceptor(userAgent))
        .build()
}
