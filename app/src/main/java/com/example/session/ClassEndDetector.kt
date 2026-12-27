package com.example.session

import java.net.URI

/**
 * Pure state machine that distinguishes genuine BigBlueButton class endings
 * from pre-entry error/ended pages and temporary network disconnects.
 */
sealed class ClassEndState {
    /** Definite meeting controls (chat, audio, users list) have not been observed yet. */
    data object NotEntered : ClassEndState()

    /** Inside an active meeting or currently unstable/offline; keep the session open. */
    data object Active : ClassEndState()

    /** End signal + missing controls detected; waiting for stability window before closing. */
    data class Pending(
        val reasonFa: String,
        val elapsedMillis: Long,
        val remainingMillis: Long
    ) : ClassEndState()

    /** Class end has stayed stable long enough; safe to complete and close the session. */
    data class Confirmed(
        val reasonFa: String
    ) : ClassEndState()
}

class ClassEndDetector(
    private val stabilityWindowMillis: Long = DEFAULT_STABILITY_WINDOW_MILLIS
) {
    private var hasConfirmedEntry: Boolean = false
    private var endCandidateSinceMillis: Long? = null
    private var endConfirmed: Boolean = false
    private var confirmedReasonFa: String = ""

    fun hasEntered(): Boolean = hasConfirmedEntry

    fun isConfirmed(): Boolean = endConfirmed

    fun reset() {
        hasConfirmedEntry = false
        endCandidateSinceMillis = null
        endConfirmed = false
        confirmedReasonFa = ""
    }

    fun evaluate(
        inspection: BbbRoomInspection,
        currentUrl: String,
        isNetworkOffline: Boolean,
        nowMillis: Long
    ): ClassEndState {
        if (endConfirmed) {
            return ClassEndState.Confirmed(confirmedReasonFa)
        }

        if (!hasConfirmedEntry) {
            if (isDefiniteMeetingEntry(inspection)) {
                hasConfirmedEntry = true
                return ClassEndState.Active
            }
            return ClassEndState.NotEntered
        }

        // Never mistake temporary loss of internet for the instructor ending the class.
        if (isNetworkOffline) {
            endCandidateSinceMillis = null
            return ClassEndState.Active
        }

        val endReason = when {
            inspection.hasMeetingEndedText -> "صفحه پایان جلسه نمایش داده شد"
            isReturnedToLmsUrl(currentUrl) -> "بازگشت خودکار به صفحه LMS"
            else -> null
        }

        val candidateActive = endReason != null && areAllMeetingControlsGone(inspection)
        if (!candidateActive) {
            endCandidateSinceMillis = null
            return ClassEndState.Active
        }

        val since = endCandidateSinceMillis ?: nowMillis.also { endCandidateSinceMillis = it }
        val elapsed = (nowMillis - since).coerceAtLeast(0L)
        return if (elapsed >= stabilityWindowMillis) {
            endConfirmed = true
            confirmedReasonFa = endReason
            ClassEndState.Confirmed(endReason)
        } else {
            ClassEndState.Pending(
                reasonFa = endReason,
                elapsedMillis = elapsed,
                remainingMillis = (stabilityWindowMillis - elapsed).coerceAtLeast(0L)
            )
        }
    }

    companion object {
        const val DEFAULT_STABILITY_WINDOW_MILLIS: Long = 6_000L

        private val DEFINITE_AUDIO_STATES = setOf(
            "connected_listen_only",
            "modal_open",
            "disconnected"
        )

        /**
         * Confirms genuine entry into a live BigBlueButton room ONLY when core meeting controls
         * (chat, audio, or users list) are observed—never from blank shells, loading spinners,
         * or waiting-room screens.
         */
        fun isDefiniteMeetingEntry(inspection: BbbRoomInspection): Boolean {
            if (inspection.isWaitingForClass || inspection.hasErrorText) return false
            return inspection.chatInputVisible ||
                inspection.chatToggleAvailable ||
                inspection.hasUsersList ||
                inspection.usersToggleAvailable ||
                inspection.audioState in DEFINITE_AUDIO_STATES
        }

        /**
         * Requires chat, audio, and users list controls to disappear simultaneously.
         */
        fun areAllMeetingControlsGone(inspection: BbbRoomInspection): Boolean {
            return !inspection.chatInputVisible &&
                !inspection.chatToggleAvailable &&
                !inspection.hasUsersList &&
                !inspection.usersToggleAvailable &&
                inspection.audioState == "unknown"
        }

        /**
         * Returns true when the WebView navigated back to an HTTPS `lms3.ui.ac.ir` page outside
         * BigBlueButton/session-launcher paths.
         */
        fun isReturnedToLmsUrl(rawUrl: String): Boolean {
            if (rawUrl.isBlank()) return false
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase().orEmpty()
            val host = uri.host?.lowercase().orEmpty()
            if (scheme != "https" || host != "lms3.ui.ac.ir") return false
            val path = uri.rawPath.orEmpty().lowercase()
            if (path.contains("/jaam/joinfuture/") ||
                path.contains("/jaam/joinfast/") ||
                path.contains("/jaam/testroom") ||
                path.contains("/bigbluebutton/") ||
                path.contains("html5client")
            ) {
                return false
            }
            return true
        }
    }
}
