package com.example.domain

/**
 * Diagnostics describing how the Today/Calendar page and the noderooms page were merged.
 */
data class ScheduleMergeDiagnostics(
    val todayCount: Int = 0,
    val nodeRoomsCount: Int = 0,
    val mergedCount: Int = 0,
    val conflictsResolvedFromToday: Int = 0,
    val duplicatesMerged: Int = 0,
    val linkUpgradedToJoinFast: Int = 0,
    val droppedInvalidOrTestRoom: Int = 0,
    val linklessNodeRoomsCount: Int = 0
)

/**
 * Result of merging the two official LMS sources (Today/Calendar + noderooms).
 *
 * Only [CompleteSuccess] may replace cached sessions in the local database.
 * Any [PartialFailure] (error, session expired, empty, or invalid in either source)
 * MUST leave the previous healthy cache completely untouched.
 */
sealed class TwoSourceMergeResult {
    data class CompleteSuccess(
        val sessions: List<ClassSession>,
        val regularNodeRoomsCount: Int,
        val supplementaryNodeRoomsCount: Int,
        val linklessNodeRoomSessions: List<NodeRoomSession> = emptyList(),
        val userDisplayName: String? = null,
        val diagnostics: ScheduleMergeDiagnostics = ScheduleMergeDiagnostics()
    ) : TwoSourceMergeResult()

    data class PartialFailure(
        val failedSourceFa: String,
        val reasonFa: String,
        val isSessionExpired: Boolean = false,
        val diagnostics: ScheduleMergeDiagnostics = ScheduleMergeDiagnostics(),
        val diagnosticSummary: String = ""
    ) : TwoSourceMergeResult()
}

data class MergedSessionsOutput(
    val sessions: List<ClassSession>,
    val linklessNodeRoomSessions: List<NodeRoomSession>,
    val diagnostics: ScheduleMergeDiagnostics
)

/**
 * Deterministic merger for Stage 3:
 * - Sources: Today/Calendar ([CalendarParseResult]) + noderooms ([NodeRoomsParseResult]).
 * - Today/Calendar is authoritative for **server status** and **end time** on conflict.
 * - Valid fields missing from Today (e.g. `UNKNOWN` status or `0L` end time) are filled from noderooms.
 * - Deduplication and stable session ID are strictly keyed on the lowercased 32-char hex
 *   from `/jaam/joinfuture/<32hex>` or `/jaam/joinfast/<32hex>(/<digits>)?`.
 * - Matched `href` is kept verbatim; the latest `joinfast` always wins and never downgrades.
 * - Rejects `testroom` and invalid hrefs.
 * - Never writes or invents local user status (always outputs local `status = SessionStatus.SCHEDULED`
 *   so [com.example.data.LocalRepository] preserves the user's real local status and flags separately).
 * - Partial failure in either source returns [TwoSourceMergeResult.PartialFailure] so cache is never wiped.
 */
object LmsScheduleMerger {

    fun mergeResults(
        calendarResult: CalendarParseResult,
        nodeRoomsResult: NodeRoomsParseResult
    ): TwoSourceMergeResult {
        when (calendarResult) {
            is CalendarParseResult.SessionExpired -> {
                return TwoSourceMergeResult.PartialFailure(
                    failedSourceFa = "تقویم/امروز",
                    reasonFa = calendarResult.reasonFa,
                    isSessionExpired = true,
                    diagnosticSummary = calendarResult.reasonFa
                )
            }
            is CalendarParseResult.ParseError -> {
                return TwoSourceMergeResult.PartialFailure(
                    failedSourceFa = "تقویم/امروز",
                    reasonFa = calendarResult.messageFa,
                    diagnosticSummary = calendarResult.diagnosticSummary
                )
            }
            is CalendarParseResult.Success -> {
                if (calendarResult.sessions.isEmpty()) {
                    return TwoSourceMergeResult.PartialFailure(
                        failedSourceFa = "تقویم/امروز",
                        reasonFa = "صفحه تقویم/امروز خالی یا بدون جلسه معتبر بود؛ کش قبلی حفظ شد.",
                        diagnosticSummary = "calendar_sessions=0"
                    )
                }
            }
        }

        when (nodeRoomsResult) {
            is NodeRoomsParseResult.SessionExpired -> {
                return TwoSourceMergeResult.PartialFailure(
                    failedSourceFa = "noderooms",
                    reasonFa = nodeRoomsResult.reasonFa,
                    isSessionExpired = true,
                    diagnosticSummary = nodeRoomsResult.reasonFa
                )
            }
            is NodeRoomsParseResult.ParseError -> {
                return TwoSourceMergeResult.PartialFailure(
                    failedSourceFa = "noderooms",
                    reasonFa = nodeRoomsResult.messageFa,
                    diagnosticSummary = nodeRoomsResult.diagnosticSummary
                )
            }
            is NodeRoomsParseResult.Success -> {
                if (nodeRoomsResult.allSessions.isEmpty()) {
                    return TwoSourceMergeResult.PartialFailure(
                        failedSourceFa = "noderooms",
                        reasonFa = "صفحه noderooms خالی یا بدون جلسه معتبر بود؛ کش قبلی حفظ شد.",
                        diagnosticSummary = "noderooms_sessions=0"
                    )
                }
            }
        }

        val merged = mergeSessions(
            todaySessions = calendarResult.sessions,
            nodeRoomSessions = nodeRoomsResult.allSessions
        )

        if (merged.sessions.isEmpty()) {
            return TwoSourceMergeResult.PartialFailure(
                failedSourceFa = "ادغام دو منبع",
                reasonFa = "پس از حذف لینک‌های نامعتبر/تست، جلسه معتبری باقی نماند؛ کش قبلی حفظ شد.",
                diagnostics = merged.diagnostics,
                diagnosticSummary = "droppedInvalidOrTestRoom=${merged.diagnostics.droppedInvalidOrTestRoom}"
            )
        }

        return TwoSourceMergeResult.CompleteSuccess(
            sessions = merged.sessions,
            regularNodeRoomsCount = nodeRoomsResult.regularSessions.size,
            supplementaryNodeRoomsCount = nodeRoomsResult.supplementarySessions.size,
            linklessNodeRoomSessions = merged.linklessNodeRoomSessions,
            userDisplayName = calendarResult.userDisplayName ?: nodeRoomsResult.userDisplayName,
            diagnostics = merged.diagnostics
        )
    }

    fun mergeSessions(
        todaySessions: List<ClassSession>,
        nodeRoomSessions: List<NodeRoomSession>
    ): MergedSessionsOutput {
        val byHex = LinkedHashMap<String, ClassSession>()
        val linkless = ArrayList<NodeRoomSession>()

        var conflictsResolvedFromToday = 0
        var duplicatesMerged = 0
        var linkUpgradedToJoinFast = 0
        var droppedInvalidOrTestRoom = 0

        // Pass 1: Seed from noderooms (preserving valid joinfast URLs, server state, and end times)
        for (nr in nodeRoomSessions) {
            val url = nr.joinUrl?.trim()
            if (url.isNullOrEmpty()) {
                linkless.add(nr)
                continue
            }
            val hex = extractValidNonTestHex(url)
            if (hex == null) {
                droppedInvalidOrTestRoom++
                continue
            }

            val incoming = ClassSession(
                id = LmsCalendarParser.stableSessionIdFromHex(hex),
                title = nr.title,
                startTimeMillis = nr.startTimeMillis,
                endTimeMillis = nr.endTimeMillis,
                joinUrl = url,
                sourceDateLabel = nr.sourceDateLabel,
                status = SessionStatus.SCHEDULED,
                serverStatus = nr.state,
                isSupplementary = nr.isSupplementary
            )

            val existing = byHex[hex]
            if (existing == null) {
                byHex[hex] = incoming
            } else {
                duplicatesMerged++
                val chosenUrl = choosePreferredUrl(existing.joinUrl, incoming.joinUrl) { upgraded ->
                    if (upgraded) linkUpgradedToJoinFast++
                }
                val resolvedServerStatus = if (incoming.serverStatus != NodeRoomSessionState.UNKNOWN) {
                    incoming.serverStatus
                } else {
                    existing.serverStatus
                }
                val resolvedStart = if (incoming.startTimeMillis > 0L) incoming.startTimeMillis else existing.startTimeMillis
                val resolvedEnd = pickValidEnd(incoming.endTimeMillis, existing.endTimeMillis, resolvedStart)
                byHex[hex] = existing.copy(
                    id = LmsCalendarParser.stableSessionIdFromHex(hex),
                    title = incoming.title.ifBlank { existing.title },
                    startTimeMillis = resolvedStart,
                    endTimeMillis = resolvedEnd,
                    joinUrl = chosenUrl,
                    sourceDateLabel = incoming.sourceDateLabel.ifBlank { existing.sourceDateLabel },
                    status = SessionStatus.SCHEDULED,
                    serverStatus = resolvedServerStatus,
                    isSupplementary = existing.isSupplementary || incoming.isSupplementary
                )
            }
        }

        // Pass 2: Merge Today/Calendar (authoritative for serverStatus and endTimeMillis on conflict)
        for (today in todaySessions) {
            val url = today.joinUrl.trim()
            val hex = extractValidNonTestHex(url)
            if (hex == null) {
                droppedInvalidOrTestRoom++
                continue
            }

            val stableId = LmsCalendarParser.stableSessionIdFromHex(hex)
            val normalizedToday = today.copy(
                id = stableId,
                joinUrl = url,
                status = SessionStatus.SCHEDULED
            )

            val existing = byHex[hex]
            if (existing == null) {
                byHex[hex] = normalizedToday
                continue
            }

            duplicatesMerged++

            // Authoritative rule: Today wins for serverStatus when specified (!= UNKNOWN)
            val todayHasStatus = normalizedToday.serverStatus != NodeRoomSessionState.UNKNOWN
            val statusConflict = todayHasStatus &&
                existing.serverStatus != NodeRoomSessionState.UNKNOWN &&
                existing.serverStatus != normalizedToday.serverStatus
            val resolvedServerStatus = if (todayHasStatus) {
                normalizedToday.serverStatus
            } else {
                existing.serverStatus
            }

            // Preserve other valid fields cleanly
            val resolvedStart = if (normalizedToday.startTimeMillis > 0L) {
                normalizedToday.startTimeMillis
            } else {
                existing.startTimeMillis
            }
            val resolvedTitle = normalizedToday.title.ifBlank { existing.title }
            val resolvedDateLabel = normalizedToday.sourceDateLabel.ifBlank { existing.sourceDateLabel }

            // Authoritative rule: Today wins for endTimeMillis when valid (> startTimeMillis)
            val todayHasValidEnd = normalizedToday.endTimeMillis > 0L &&
                (resolvedStart <= 0L || normalizedToday.endTimeMillis > resolvedStart)
            val existingHasValidEnd = existing.endTimeMillis > 0L &&
                (resolvedStart <= 0L || existing.endTimeMillis > resolvedStart)
            val endConflict = todayHasValidEnd && existingHasValidEnd &&
                existing.endTimeMillis != normalizedToday.endTimeMillis
            val resolvedEnd = when {
                todayHasValidEnd -> normalizedToday.endTimeMillis
                existingHasValidEnd -> existing.endTimeMillis
                else -> 0L
            }

            if (statusConflict || endConflict) {
                conflictsResolvedFromToday++
            }

            val chosenUrl = choosePreferredUrl(existing.joinUrl, normalizedToday.joinUrl) { upgraded ->
                if (upgraded) linkUpgradedToJoinFast++
            }

            byHex[hex] = ClassSession(
                id = stableId,
                title = resolvedTitle,
                startTimeMillis = resolvedStart,
                endTimeMillis = resolvedEnd,
                joinUrl = chosenUrl,
                sourceDateLabel = resolvedDateLabel,
                status = SessionStatus.SCHEDULED,
                serverStatus = resolvedServerStatus,
                isSupplementary = existing.isSupplementary || normalizedToday.isSupplementary
            )
        }

        val sorted = byHex.values.sortedBy { it.startTimeMillis }
        return MergedSessionsOutput(
            sessions = sorted,
            linklessNodeRoomSessions = linkless,
            diagnostics = ScheduleMergeDiagnostics(
                todayCount = todaySessions.size,
                nodeRoomsCount = nodeRoomSessions.size,
                mergedCount = sorted.size,
                conflictsResolvedFromToday = conflictsResolvedFromToday,
                duplicatesMerged = duplicatesMerged,
                linkUpgradedToJoinFast = linkUpgradedToJoinFast,
                droppedInvalidOrTestRoom = droppedInvalidOrTestRoom,
                linklessNodeRoomsCount = linkless.size
            )
        )
    }

    private fun extractValidNonTestHex(url: String): String? {
        if (url.contains("testroom", ignoreCase = true)) return null
        return LmsCalendarParser.extractNormalizedSessionHex(url)
    }

    private fun pickValidEnd(primaryEnd: Long, fallbackEnd: Long, startMillis: Long): Long {
        val primaryValid = primaryEnd > 0L && (startMillis <= 0L || primaryEnd > startMillis)
        if (primaryValid) return primaryEnd
        val fallbackValid = fallbackEnd > 0L && (startMillis <= 0L || fallbackEnd > startMillis)
        return if (fallbackValid) fallbackEnd else 0L
    }

    /**
     * Always keeps href verbatim. Prefers the latest `joinfast` URL and never downgrades
     * a `joinfast` URL back to `joinfuture`.
     */
    private fun choosePreferredUrl(
        existingUrl: String,
        incomingUrl: String,
        onUpgraded: (Boolean) -> Unit
    ): String {
        val existingFast = LmsCalendarParser.isJoinFastUrl(existingUrl)
        val incomingFast = LmsCalendarParser.isJoinFastUrl(incomingUrl)
        return when {
            incomingFast -> {
                onUpgraded(!existingFast || existingUrl != incomingUrl)
                incomingUrl
            }
            existingFast -> {
                onUpgraded(false)
                existingUrl
            }
            else -> {
                onUpgraded(false)
                incomingUrl.ifBlank { existingUrl }
            }
        }
    }
}
