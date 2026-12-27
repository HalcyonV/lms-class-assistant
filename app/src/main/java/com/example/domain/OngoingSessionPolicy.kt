package com.example.domain

/**
 * Policy governing ongoing-session visibility, immediate auto-join selection,
 * and late-join greeting confirmation.
 *
 * Uses the app's existing 3-hour window when a class has no explicit end time,
 * and the existing 10-minute grace threshold to distinguish normal on-time entry
 * from a late join.
 */
object OngoingSessionPolicy {
    const val DEFAULT_UNKNOWN_DURATION_MILLIS: Long = 3 * 60 * 60_000L
    const val LATE_JOIN_THRESHOLD_MILLIS: Long = 10 * 60_000L

    /**
     * Returns the explicit end time when known, otherwise `startTimeMillis + 3h`.
     */
    fun effectiveEndTimeMillis(session: ClassSession): Long {
        return when {
            session.endTimeMillis > 0L -> session.endTimeMillis
            session.startTimeMillis > 0L -> session.startTimeMillis + DEFAULT_UNKNOWN_DURATION_MILLIS
            else -> 0L
        }
    }

    /**
     * Returns true for truly finished or cancelled classes.
     */
    fun isEnded(session: ClassSession, nowMillis: Long): Boolean {
        if (session.status == SessionStatus.COMPLETED || session.status == SessionStatus.CANCELLED) {
            return true
        }
        val effectiveEnd = effectiveEndTimeMillis(session)
        return session.startTimeMillis > 0L && effectiveEnd > 0L && effectiveEnd <= nowMillis
    }

    /**
     * Returns true when a real (non-dry-run) class has started and has not yet ended.
     */
    fun isOngoing(session: ClassSession, nowMillis: Long): Boolean {
        if (session.isDryRun) return false
        if (isEnded(session, nowMillis)) return false
        val effectiveEnd = effectiveEndTimeMillis(session)
        return session.startTimeMillis > 0L && nowMillis in session.startTimeMillis until effectiveEnd
    }

    /**
     * Returns true when entering a session at [nowMillis] is considered late
     * (at least [thresholdMillis] after [startTimeMillis]).
     */
    fun isLateJoin(
        startTimeMillis: Long,
        nowMillis: Long,
        thresholdMillis: Long = LATE_JOIN_THRESHOLD_MILLIS
    ): Boolean {
        return startTimeMillis > 0L && nowMillis - startTimeMillis >= thresholdMillis
    }

    /**
     * Evaluates whether joining now is late using the server-adjusted clock
     * (safely falls back to the device clock when no valid server `Date` header was received).
     */
    fun isLateJoinWithServerClock(
        startTimeMillis: Long,
        serverClock: ServerClock,
        deviceNowMillis: Long? = null,
        thresholdMillis: Long = LATE_JOIN_THRESHOLD_MILLIS
    ): Boolean {
        val adjustedNow = if (deviceNowMillis != null) {
            serverClock.adjustedNowMillis(deviceNowMillis)
        } else {
            serverClock.adjustedNowMillis()
        }
        return isLateJoin(
            startTimeMillis = startTimeMillis,
            nowMillis = adjustedNow,
            thresholdMillis = thresholdMillis
        )
    }

    /**
     * Returns true only when [session] carries a valid strict Stage 1 `joinfuture`/`joinfast` URL
     * and is not a `testroom` link.
     */
    fun hasValidLiveJoinLink(session: ClassSession): Boolean {
        val url = session.joinUrl.trim()
        if (url.isEmpty()) return false
        if (url.contains("testroom", ignoreCase = true)) return false
        return LmsCalendarParser.extractNormalizedSessionHex(url) != null
    }

    /**
     * Returns true when a real class is currently live (either explicitly reported as `LIVE_NOW`
     * by the server and not locally/temporally ended, or within its active start..end window
     * when not marked `NOT_HELD`).
     */
    fun isLiveNow(session: ClassSession, nowMillis: Long): Boolean {
        if (session.isDryRun) return false
        if (isEnded(session, nowMillis)) return false
        if (session.serverStatus == NodeRoomSessionState.NOT_HELD) return false
        if (session.serverStatus == NodeRoomSessionState.LIVE_NOW) return true
        return isOngoing(session, nowMillis)
    }

    /**
     * Returns ALL currently live sessions (never just the first one),
     * ordered logically by earliest effective end time, then start time, then title.
     */
    fun getLiveSessionsSorted(
        sessions: List<ClassSession>,
        nowMillis: Long
    ): List<ClassSession> {
        return sessions
            .filter { isLiveNow(it, nowMillis) }
            .sortedWith(
                compareBy<ClassSession> { effectiveEndTimeMillis(it) }
                    .thenBy { it.startTimeMillis }
                    .thenBy { it.title }
            )
    }

    /**
     * Filters out truly ended/cancelled classes, placing ALL live sessions first
     * (sorted by effective end time) followed by upcoming sessions (sorted by start time).
     */
    fun filterVisibleSessions(
        sessions: List<ClassSession>,
        nowMillis: Long
    ): List<ClassSession> {
        val nonEnded = sessions.filterNot { isEnded(it, nowMillis) }
        val live = getLiveSessionsSorted(nonEnded, nowMillis)
        val liveIds = live.mapTo(HashSet()) { it.id }
        val upcoming = nonEnded
            .filterNot { it.id in liveIds }
            .sortedBy { it.startTimeMillis }
        return live + upcoming
    }

    /**
     * Picks the highest-priority live session that should be auto-joined immediately
     * (earliest effective end time first). Returns null when global auto-join is disabled
     * or no eligible live session with a valid join link exists.
     */
    fun findOngoingAutoJoinCandidate(
        sessions: List<ClassSession>,
        globalAutoJoinEnabled: Boolean,
        nowMillis: Long,
        alreadyAutoJoinedIds: Set<String> = emptySet()
    ): ClassSession? {
        if (!globalAutoJoinEnabled) return null
        return getLiveSessionsSorted(sessions, nowMillis)
            .firstOrNull { session ->
                session.autoJoinEnabled &&
                    hasValidLiveJoinLink(session) &&
                    session.status != SessionStatus.ACTIVE_LISTENING &&
                    session.status != SessionStatus.JOINING &&
                    session.id !in alreadyAutoJoinedIds
            }
    }

    sealed class LiveJoinCheckResult {
        data class ReadyToJoin(
            val session: ClassSession,
            val isLateJoin: Boolean
        ) : LiveJoinCheckResult()

        data class NeedsQuickRefresh(
            val reasonFa: String,
            val isEnded: Boolean = false
        ) : LiveJoinCheckResult()
    }

    /**
     * Validates a manual or automatic immediate join attempt using the Stage 4 server clock.
     * Prevents crashing or opening invalid/ended links and triggers a clean quick refresh message.
     */
    fun validateLiveJoinAttempt(
        session: ClassSession,
        serverClock: ServerClock,
        nowMillis: Long = serverClock.adjustedNowMillis(),
        allowTestRoom: Boolean = false
    ): LiveJoinCheckResult {
        if (allowTestRoom) {
            return LiveJoinCheckResult.ReadyToJoin(session = session, isLateJoin = false)
        }
        if (isEnded(session, nowMillis)) {
            return LiveJoinCheckResult.NeedsQuickRefresh(
                reasonFa = "این جلسه پایان یافته است؛ در حال تازه‌سازی سریع برنامه...",
                isEnded = true
            )
        }
        if (session.serverStatus == NodeRoomSessionState.NOT_HELD) {
            return LiveJoinCheckResult.NeedsQuickRefresh(
                reasonFa = "این جلسه طبق وضعیت سرور برگزار نشده است؛ در حال تازه‌سازی سریع برنامه...",
                isEnded = false
            )
        }
        if (!hasValidLiveJoinLink(session)) {
            return LiveJoinCheckResult.NeedsQuickRefresh(
                reasonFa = "لینک معتبر ورود زنده برای این کلاس در دسترس نیست؛ در حال تازه‌سازی سریع برنامه...",
                isEnded = false
            )
        }
        return LiveJoinCheckResult.ReadyToJoin(
            session = session,
            isLateJoin = isLateJoin(session.startTimeMillis, nowMillis)
        )
    }
}

enum class LateGreetingDecision {
    AUTO_SEND,
    PROMPT_USER,
    SEND_ONCE,
    SKIP,
    WAIT
}

/**
 * Pure state controller enforcing confirmation before sending the automatic greeting
 * on late joins, while preserving automatic on-time greeting behavior untouched.
 */
class LateJoinGreetingController {
    private var isLateJoinSession: Boolean = false
    private var decided: Boolean = false
    private var approved: Boolean = false
    private var approveDispatched: Boolean = false
    private var promptVisible: Boolean = false
    private var closed: Boolean = false

    fun reset(isLateJoin: Boolean) {
        isLateJoinSession = isLateJoin
        decided = false
        approved = false
        approveDispatched = false
        promptVisible = false
        closed = false
    }

    fun isApproved(): Boolean = approved
    fun isDecided(): Boolean = decided
    fun isPromptVisible(): Boolean = promptVisible
    fun isDefaultDecline(): Boolean = isLateJoinSession

    fun evaluateOnConnected(
        isLateJoin: Boolean,
        greetingEnabled: Boolean,
        alreadySent: Boolean,
        sessionClosed: Boolean
    ): LateGreetingDecision {
        if (closed || sessionClosed || !greetingEnabled || alreadySent) {
            promptVisible = false
            return LateGreetingDecision.WAIT
        }
        isLateJoinSession = isLateJoin
        if (!isLateJoinSession) {
            promptVisible = false
            return LateGreetingDecision.AUTO_SEND
        }
        if (!decided) {
            promptVisible = true
            return LateGreetingDecision.PROMPT_USER
        }
        return if (approved) LateGreetingDecision.SEND_ONCE else LateGreetingDecision.SKIP
    }

    /**
     * Approves sending the late-join greeting. Returns true strictly once to guard against double-taps
     * and never returns true after the session has closed.
     */
    fun onApprove(sessionClosed: Boolean): Boolean {
        if (closed || sessionClosed || approveDispatched || (decided && !approved)) {
            promptVisible = false
            return false
        }
        decided = true
        approved = true
        approveDispatched = true
        promptVisible = false
        return true
    }

    fun onDecline() {
        if (approveDispatched) return
        decided = true
        approved = false
        promptVisible = false
    }

    fun onSessionClosed() {
        closed = true
        promptVisible = false
    }
}
