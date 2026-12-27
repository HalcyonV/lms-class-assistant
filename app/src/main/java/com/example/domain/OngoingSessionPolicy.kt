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
     * Filters out truly ended/cancelled classes while keeping ongoing and upcoming sessions,
     * sorted chronologically by start time.
     */
    fun filterVisibleSessions(
        sessions: List<ClassSession>,
        nowMillis: Long
    ): List<ClassSession> {
        return sessions
            .filterNot { isEnded(it, nowMillis) }
            .sortedBy { it.startTimeMillis }
    }

    /**
     * Picks an ongoing session that should be auto-joined immediately after install/sync.
     * Returns null when global auto-join is disabled or no eligible ongoing session exists.
     */
    fun findOngoingAutoJoinCandidate(
        sessions: List<ClassSession>,
        globalAutoJoinEnabled: Boolean,
        nowMillis: Long,
        alreadyAutoJoinedIds: Set<String> = emptySet()
    ): ClassSession? {
        if (!globalAutoJoinEnabled) return null
        return sessions
            .filter { session ->
                isOngoing(session, nowMillis) &&
                    session.autoJoinEnabled &&
                    session.status != SessionStatus.ACTIVE_LISTENING &&
                    session.status != SessionStatus.JOINING &&
                    session.id !in alreadyAutoJoinedIds
            }
            .minByOrNull { effectiveEndTimeMillis(it) }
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
