package net.nover.android.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import net.nover.android.core.net.ApiUrlPolicy
import okhttp3.HttpUrl

enum class ApiSource { Build, Developer, None }

data class ApiEndpoint(val root: HttpUrl?, val source: ApiSource) {
    val configured: Boolean get() = root != null
}

/**
 * Which NOVER API the app talks to: the URL baked into the build
 * (BuildConfig.API_BASE_URL, HTTPS only) or, in debug builds only, a URL the
 * developer typed in (which may be plain HTTP to a local/private host).
 */
class ApiConfig(
    private val buildUrl: String,
    val isDebugBuild: Boolean,
    private val prefs: AppPreferences,
    scope: CoroutineScope,
) {
    val endpoint: StateFlow<ApiEndpoint> = prefs.developerApiUrl
        .map(::resolve)
        .stateIn(scope, SharingStarted.Eagerly, resolve(prefs.developerApiUrl.value))

    fun root(): HttpUrl? = resolve(prefs.developerApiUrl.value).root

    val allowDevCleartext: Boolean get() = isDebugBuild

    /** Validates and stores a developer URL (debug builds only); empty clears it. */
    fun setDeveloperUrl(input: String): ApiUrlPolicy.Result? {
        check(isDebugBuild) { "developer API URL is only available in debug builds" }
        val text = input.trim()
        if (text.isEmpty()) {
            prefs.setDeveloperApiUrl("")
            return null
        }
        val result = ApiUrlPolicy.normalizeBaseUrl(text, allowDevCleartext = true)
        if (result is ApiUrlPolicy.Result.Valid) prefs.setDeveloperApiUrl(result.root.toString())
        return result
    }

    private fun resolve(developerUrl: String): ApiEndpoint {
        if (isDebugBuild && developerUrl.isNotBlank()) {
            val dev = ApiUrlPolicy.normalizeBaseUrl(developerUrl, allowDevCleartext = true)
            if (dev is ApiUrlPolicy.Result.Valid) return ApiEndpoint(dev.root, ApiSource.Developer)
        }
        val built = ApiUrlPolicy.normalizeBaseUrl(buildUrl, allowDevCleartext = false)
        if (built is ApiUrlPolicy.Result.Valid) return ApiEndpoint(built.root, ApiSource.Build)
        return ApiEndpoint(null, ApiSource.None)
    }
}
