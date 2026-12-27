package com.example.domain

import org.json.JSONObject
import java.net.URI

/**
 * Official repository distribution endpoints for `HalcyonV/lms-class-assistant`.
 *
 * - Download page: https://halcyonv.github.io/lms-class-assistant/ (README.md, docs/index.html)
 * - Version manifest: https://halcyonv.github.io/lms-class-assistant/version.json (docs/version.json)
 * - Releases page: https://github.com/HalcyonV/lms-class-assistant/releases/tag/v1.0.0
 */
object AppUpdateConfig {
    const val DOWNLOAD_PAGE_URL = "https://halcyonv.github.io/lms-class-assistant/"
    const val RELEASES_PAGE_URL = "https://github.com/HalcyonV/lms-class-assistant/releases/tag/v1.0.0"
    const val VERSION_INFO_URL = "https://halcyonv.github.io/lms-class-assistant/version.json"

    const val CONNECT_TIMEOUT_SECONDS = 5L
    const val READ_TIMEOUT_SECONDS = 5L
    const val WRITE_TIMEOUT_SECONDS = 5L
    const val CALL_TIMEOUT_SECONDS = 6L
    const val MAX_RESPONSE_BYTES = 64 * 1024L
}

data class RemoteVersionInfo(
    val versionCode: Int,
    val minSupportedVersionCode: Int,
    val versionName: String? = null,
    val downloadUrl: String = AppUpdateConfig.DOWNLOAD_PAGE_URL
)

enum class UpdateBannerKind {
    NONE,
    OPTIONAL,
    REQUIRED
}

data class AppUpdateBannerState(
    val kind: UpdateBannerKind = UpdateBannerKind.NONE,
    val remoteVersionCode: Int = 0,
    val minSupportedVersionCode: Int = 0,
    val remoteVersionName: String? = null,
    val downloadUrl: String = AppUpdateConfig.DOWNLOAD_PAGE_URL
)

/**
 * Pure update-evaluation and validation logic:
 * - Compares strictly by numeric `versionCode` (never by `versionName` string).
 * - Enforces HTTPS-only URLs and keeps downloads pointed at the official project page.
 * - Never triggers in-app APK installation or requires `REQUEST_INSTALL_PACKAGES`.
 */
object AppUpdatePolicy {

    private const val ALLOWED_PAGES_HOST = "halcyonv.github.io"
    private const val ALLOWED_GITHUB_HOST = "github.com"
    private const val ALLOWED_PAGES_PREFIX = "/lms-class-assistant"
    private const val ALLOWED_GITHUB_PREFIX = "/HalcyonV/lms-class-assistant"

    fun parseVersionJson(rawJson: String): RemoteVersionInfo? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val obj = JSONObject(trimmed)
            val versionCode = readStrictInt(obj, "versionCode", required = true) ?: return null
            if (versionCode <= 0) return null

            val minSupported = readStrictInt(obj, "minSupportedVersionCode", required = false) ?: 0
            if (obj.has("minSupportedVersionCode") && !obj.isNull("minSupportedVersionCode")) {
                val checked = readStrictInt(obj, "minSupportedVersionCode", required = true) ?: return null
                if (checked < 0) return null
            }

            val rawName = if (obj.has("versionName") && !obj.isNull("versionName")) {
                obj.opt("versionName") as? String
            } else {
                null
            }
            val cleanName = rawName?.trim()?.takeIf { it.isNotEmpty() }

            val rawDownloadUrl = if (obj.has("downloadUrl") && !obj.isNull("downloadUrl")) {
                obj.opt("downloadUrl") as? String
            } else {
                null
            }
            RemoteVersionInfo(
                versionCode = versionCode,
                minSupportedVersionCode = minSupported,
                versionName = cleanName,
                downloadUrl = resolveSafeDownloadUrl(rawDownloadUrl)
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads a strictly numeric integer JSON field (rejects strings, booleans, and non-integer numbers).
     */
    private fun readStrictInt(obj: JSONObject, key: String, required: Boolean): Int? {
        if (!obj.has(key) || obj.isNull(key)) {
            return if (required) null else 0
        }
        val value = obj.opt(key) ?: return null
        return when (value) {
            is Int -> value
            is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
            is Short -> value.toInt()
            is Byte -> value.toInt()
            else -> null
        }
    }

    fun evaluate(
        currentVersionCode: Int,
        remote: RemoteVersionInfo,
        dismissedVersionCode: Int
    ): AppUpdateBannerState {
        if (remote.versionCode <= 0 || currentVersionCode <= 0) {
            return AppUpdateBannerState(kind = UpdateBannerKind.NONE)
        }
        val safeUrl = resolveSafeDownloadUrl(remote.downloadUrl)
        if (currentVersionCode < remote.minSupportedVersionCode) {
            return AppUpdateBannerState(
                kind = UpdateBannerKind.REQUIRED,
                remoteVersionCode = remote.versionCode,
                minSupportedVersionCode = remote.minSupportedVersionCode,
                remoteVersionName = remote.versionName,
                downloadUrl = safeUrl
            )
        }
        if (remote.versionCode > currentVersionCode && dismissedVersionCode != remote.versionCode) {
            return AppUpdateBannerState(
                kind = UpdateBannerKind.OPTIONAL,
                remoteVersionCode = remote.versionCode,
                minSupportedVersionCode = remote.minSupportedVersionCode,
                remoteVersionName = remote.versionName,
                downloadUrl = safeUrl
            )
        }
        return AppUpdateBannerState(kind = UpdateBannerKind.NONE)
    }

    fun isHttpsUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        return try {
            val uri = URI(trimmed)
            uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Appends a cache-busting query parameter to a valid HTTPS URL.
     * Returns null for blank, malformed, or non-HTTPS URLs.
     */
    fun buildNoCacheUrl(baseUrl: String, cacheBustMillis: Long): String? {
        val trimmed = baseUrl.trim()
        if (!isHttpsUrl(trimmed)) return null
        val separator = if (trimmed.contains("?")) "&" else "?"
        val withoutFragment = trimmed.substringBefore('#')
        val fragment = if (trimmed.contains('#')) "#" + trimmed.substringAfter('#') else ""
        return "${withoutFragment}${separator}ts=$cacheBustMillis$fragment"
    }

    /**
     * Ensures the download button strictly opens HTTPS links belonging to the official
     * `HalcyonV/lms-class-assistant` repository/download page, defaulting to [AppUpdateConfig.DOWNLOAD_PAGE_URL].
     */
    fun resolveSafeDownloadUrl(candidate: String?): String {
        val trimmed = candidate?.trim().orEmpty()
        if (trimmed.isEmpty() || !isHttpsUrl(trimmed)) {
            return AppUpdateConfig.DOWNLOAD_PAGE_URL
        }
        return try {
            val uri = URI(trimmed)
            val host = uri.host?.lowercase().orEmpty()
            val path = uri.path.orEmpty()
            val allowedPages = host == ALLOWED_PAGES_HOST &&
                (path.isEmpty() || path == "/" || path.startsWith(ALLOWED_PAGES_PREFIX, ignoreCase = true))
            val allowedGithub = host == ALLOWED_GITHUB_HOST &&
                path.startsWith(ALLOWED_GITHUB_PREFIX, ignoreCase = true)
            if (allowedPages || allowedGithub) trimmed else AppUpdateConfig.DOWNLOAD_PAGE_URL
        } catch (_: Exception) {
            AppUpdateConfig.DOWNLOAD_PAGE_URL
        }
    }
}
