package com.example.domain

import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Tracks the clock offset between the official LMS server (`Date` HTTP response header)
 * and the local device clock: `offsetMillis = serverTimeMillis - deviceTimeMillis`.
 *
 * - Positive offset: server is ahead of device.
 * - Negative offset: server is behind device.
 * - If no valid `Date` header has been received (missing or malformed), falls back safely
 *   to the device clock (`offsetMillis = 0L`) and never crashes.
 */
class ServerClock(
    private val deviceClock: () -> Long = { System.currentTimeMillis() }
) {
    @Volatile
    private var offsetMillis: Long = 0L

    @Volatile
    private var hasServerSync: Boolean = false

    @Volatile
    private var lastSyncedAtDeviceMillis: Long = 0L

    @Volatile
    private var pendingJumpOffsetMillis: Long? = null

    fun currentOffsetMillis(): Long = offsetMillis

    fun isSynced(): Boolean = hasServerSync

    fun lastSyncedAtDeviceMillis(): Long = lastSyncedAtDeviceMillis

    /**
     * Returns the current epoch timestamp adjusted to the server clock
     * (`deviceNowMillis + offsetMillis`), or plain [deviceNowMillis] when unsynced.
     */
    fun adjustedNowMillis(deviceNowMillis: Long = deviceClock()): Long {
        return deviceNowMillis + offsetMillis
    }

    /**
     * Parses an HTTP `Date` header and updates the stored server-device offset.
     * Missing, blank, or invalid headers are safely ignored without crashing or corrupting state.
     *
     * @return true if the header was valid and the offset was updated.
     */
    fun updateFromDateHeader(
        dateHeader: String?,
        deviceNowMillis: Long = deviceClock()
    ): Boolean {
        val serverMillis = parseHttpDateMillis(dateHeader) ?: return false
        val newOffset = serverMillis - deviceNowMillis
        // Reject implausible server/device skew (> 24h)
        if (kotlin.math.abs(newOffset) > MAX_OFFSET_MILLIS) return false
        // Guard against sudden jumps (> 1h) relative to an already-synced offset:
        // a single outlier response is staged and only accepted if a consecutive response confirms it.
        if (hasServerSync && kotlin.math.abs(newOffset - offsetMillis) > MAX_JUMP_MILLIS) {
            val pending = pendingJumpOffsetMillis
            if (pending != null && kotlin.math.abs(newOffset - pending) <= PENDING_JUMP_TOLERANCE_MILLIS) {
                offsetMillis = newOffset
                hasServerSync = true
                lastSyncedAtDeviceMillis = deviceNowMillis
                pendingJumpOffsetMillis = null
                return true
            }
            pendingJumpOffsetMillis = newOffset
            return false
        }
        offsetMillis = newOffset
        hasServerSync = true
        lastSyncedAtDeviceMillis = deviceNowMillis
        pendingJumpOffsetMillis = null
        return true
    }

    /**
     * Restores a previously persisted offset from local storage across app restarts.
     * Offsets exceeding [MAX_OFFSET_MILLIS] are rejected safely.
     */
    fun restoreOffset(savedOffsetMillis: Long, markSynced: Boolean = true) {
        pendingJumpOffsetMillis = null
        if (kotlin.math.abs(savedOffsetMillis) > MAX_OFFSET_MILLIS) {
            offsetMillis = 0L
            hasServerSync = false
            lastSyncedAtDeviceMillis = 0L
            return
        }
        offsetMillis = savedOffsetMillis
        hasServerSync = markSynced
    }

    /**
     * Resets back to the plain device clock.
     */
    fun resetToDeviceClock() {
        offsetMillis = 0L
        hasServerSync = false
        lastSyncedAtDeviceMillis = 0L
        pendingJumpOffsetMillis = null
    }

    companion object {
        const val MAX_OFFSET_MILLIS: Long = 24L * 60 * 60_000L
        const val MAX_JUMP_MILLIS: Long = 60 * 60_000L
        const val PENDING_JUMP_TOLERANCE_MILLIS: Long = 2 * 60_000L

        // Reject obviously bogus dates (e.g. epoch 0 / before year 2000)
        private const val MIN_VALID_EPOCH_MILLIS = 946_684_800_000L // 2000-01-01T00:00:00Z

        private val GMT_TIME_ZONE: TimeZone = TimeZone.getTimeZone("GMT")

        private val HTTP_DATE_PATTERNS = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz", // IMF-fixdate (RFC 7231)
            "EEEE, dd-MMM-yy HH:mm:ss zzz",  // RFC 850
            "EEE MMM d HH:mm:ss yyyy"        // ANSI C asctime()
        )

        /**
         * Parses an RFC 7231 / RFC 850 / asctime HTTP `Date` header into UTC epoch milliseconds.
         * Returns null safely on missing, blank, or malformed headers.
         */
        fun parseHttpDateMillis(rawHeader: String?): Long? {
            val header = rawHeader?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            for (pattern in HTTP_DATE_PATTERNS) {
                try {
                    val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                        isLenient = false
                        timeZone = GMT_TIME_ZONE
                    }
                    val pos = ParsePosition(0)
                    val parsed = fmt.parse(header, pos) ?: continue
                    if (pos.index != header.length) continue
                    val millis = parsed.time
                    if (millis >= MIN_VALID_EPOCH_MILLIS) {
                        return millis
                    }
                } catch (_: Exception) {
                    // Try next HTTP-date format safely
                }
            }
            return null
        }
    }
}
