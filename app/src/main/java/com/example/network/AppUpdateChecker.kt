package com.example.network

import com.example.domain.AppUpdateConfig
import com.example.domain.AppUpdatePolicy
import com.example.domain.RemoteVersionInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

sealed class AppUpdateCheckResult {
    data class Available(val info: RemoteVersionInfo) : AppUpdateCheckResult()
    data object Unconfigured : AppUpdateCheckResult()
    data object Failed : AppUpdateCheckResult()
}

/**
 * Fetches the remote HTTPS version manifest with strict anti-cache headers,
 * a cache-busting query parameter, and short timeouts so the app never hangs.
 *
 * Failures (network errors, timeouts, non-2xx responses, invalid JSON) return
 * [AppUpdateCheckResult.Failed] silently without crashing or showing a banner.
 */
class AppUpdateChecker(
    baseClient: OkHttpClient = OkHttpClient(),
    private val versionUrl: String = AppUpdateConfig.VERSION_INFO_URL,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    val client: OkHttpClient = baseClient.newBuilder()
        .cache(null)
        .connectTimeout(AppUpdateConfig.CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(AppUpdateConfig.READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(AppUpdateConfig.WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(AppUpdateConfig.CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun buildRequest(
        url: String = versionUrl,
        cacheBustMillis: Long = nowProvider()
    ): Request? {
        val noCacheUrl = AppUpdatePolicy.buildNoCacheUrl(url, cacheBustMillis) ?: return null
        return Request.Builder()
            .url(noCacheUrl)
            .get()
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("Cache-Control", "no-cache, no-store, max-age=0")
            .header("Pragma", "no-cache")
            .header("Accept", "application/json")
            .build()
    }

    suspend fun checkForUpdate(): AppUpdateCheckResult = withContext(Dispatchers.IO) {
        if (versionUrl.isBlank()) {
            return@withContext AppUpdateCheckResult.Unconfigured
        }
        val request = buildRequest() ?: return@withContext AppUpdateCheckResult.Failed
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext AppUpdateCheckResult.Failed
                }
                if (!response.request.url.isHttps) {
                    return@withContext AppUpdateCheckResult.Failed
                }
                val body = response.body ?: return@withContext AppUpdateCheckResult.Failed
                val declaredLength = body.contentLength()
                if (declaredLength > AppUpdateConfig.MAX_RESPONSE_BYTES) {
                    return@withContext AppUpdateCheckResult.Failed
                }
                val source = body.source()
                source.request(AppUpdateConfig.MAX_RESPONSE_BYTES + 1L)
                if (source.buffer.size > AppUpdateConfig.MAX_RESPONSE_BYTES) {
                    return@withContext AppUpdateCheckResult.Failed
                }
                val raw = source.buffer.readUtf8()
                val parsed = AppUpdatePolicy.parseVersionJson(raw)
                    ?: return@withContext AppUpdateCheckResult.Failed
                AppUpdateCheckResult.Available(parsed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AppUpdateCheckResult.Failed
        }
    }
}
