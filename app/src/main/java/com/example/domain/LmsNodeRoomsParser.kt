package com.example.domain

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.security.MessageDigest
import java.util.Locale

/**
 * Recognized session statuses on https://lms3.ui.ac.ir/pages/noderooms.
 * Unknown/unrecognized status text always maps to [UNKNOWN] with [isLive] = false
 * so it never crashes and never falsely treats a class as live.
 */
enum class NodeRoomSessionState(val labelFa: String, val isLive: Boolean) {
    NOT_HELD("برگزار نشده", isLive = false),
    LIVE_NOW("زمان برگزاری", isLive = true),
    UPCOMING("فرانرسیده", isLive = false),
    UNKNOWN("نامشخص", isLive = false)
}

/**
 * Parsed session entry from https://lms3.ui.ac.ir/pages/noderooms.
 */
data class NodeRoomSession(
    val id: String,
    val courseName: String,
    val groupCode: String,
    val sessionNumber: Int,
    val title: String,
    val jalaliDate: SimpleDateYmd,
    val sourceDateLabel: String,
    val startTimeMillis: Long,
    val endTimeMillis: Long,
    val startTimeText: String,
    val endTimeText: String,
    val state: NodeRoomSessionState,
    val rawStateText: String,
    val isSupplementary: Boolean,
    val joinUrl: String?,
    val normalizedHex: String?
) {
    /**
     * Converts to [ClassSession] only when a valid verbatim join URL exists.
     * Preserves Stage 1 stable hex-based ID and verbatim joinUrl.
     */
    fun toClassSession(): ClassSession? {
        val url = joinUrl?.takeIf { it.isNotBlank() } ?: return null
        return ClassSession(
            id = id,
            title = title,
            startTimeMillis = startTimeMillis,
            endTimeMillis = endTimeMillis,
            joinUrl = url,
            sourceDateLabel = sourceDateLabel,
            status = SessionStatus.SCHEDULED,
            serverStatus = state,
            isSupplementary = isSupplementary
        )
    }
}

data class NodeRoomsParseDiagnostics(
    val totalCandidateBlocks: Int = 0,
    val regularSessionsCount: Int = 0,
    val supplementarySessionsCount: Int = 0,
    val unknownStateCount: Int = 0,
    val rejectedTestRoomCount: Int = 0,
    val rejectedMenuCount: Int = 0,
    val rejectedInvalidDateOrTimeCount: Int = 0,
    val rejectedInvalidHrefCount: Int = 0,
    val duplicateMergedCount: Int = 0,
    val firstRejectedSample: String = ""
)

sealed class NodeRoomsParseResult {
    data class Success(
        val regularSessions: List<NodeRoomSession>,
        val supplementarySessions: List<NodeRoomSession>,
        val userDisplayName: String? = null,
        val diagnostics: NodeRoomsParseDiagnostics = NodeRoomsParseDiagnostics()
    ) : NodeRoomsParseResult() {
        val allSessions: List<NodeRoomSession>
            get() = regularSessions + supplementarySessions
    }

    data class SessionExpired(
        val reasonFa: String = "نشست کاربری در سامانه LMS فعال نیست."
    ) : NodeRoomsParseResult()

    data class ParseError(
        val messageFa: String,
        val diagnosticSummary: String,
        val diagnostics: NodeRoomsParseDiagnostics = NodeRoomsParseDiagnostics(),
        val userDisplayName: String? = null
    ) : NodeRoomsParseResult()
}

/**
 * Parser for https://lms3.ui.ac.ir/pages/noderooms.
 *
 * Extracts:
 * - Course name, group code, and session number from `<course> <group>-جلسه <N>`
 * - Jalali date with Persian month name and 2-digit (or 4-digit) year (e.g. `۰۶ دی ۰۵` -> 1405/10/06)
 * - Start and end times (e.g. `ساعت ۱۴:۰۰ - ۱۶:۰۰` -> Asia/Tehran epoch millis)
 * - Status: «برگزار نشده», «زمان برگزاری», «فرانرسیده», or safe neutral «نامشخص» (`isLive = false`)
 * - «جلسات تکمیلی» section kept separate so supplementary sessions are never lost, mixed, or duplicated
 * - Stage 1 `joinfuture`/`joinfast` links with lowercased 32-hex stable ID and verbatim `href`
 * - Rejects `testroom` and navigation/menu links
 */
class LmsNodeRoomsParser(
    private val extraAllowedHost: String = ""
) {
    private val menuBlacklistNormalized = listOf(
        "خروج", "اطلاعیه", "راهنما", "پشتیبانی", "پروفایل", "صفحه اصلی", "داشبورد",
        "تنظیمات", "دروس من", "درس های من", "تقویم", "پیام ها", "اعلان ها",
        "تغییر رمز", "تماس با ما", "پرسش های متداول", "بازگشت", "جلسه تست", "logout", "help"
    ).map { PersianTextUtils.normalizePersianForMatch(it) }

    private val supplementaryHeaderMarkers = listOf(
        "جلسات تکمیلی",
        "جلسه تکمیلی",
        "کلاس های تکمیلی",
        "جلسات جبرانی"
    ).map { PersianTextUtils.normalizePersianForMatch(it) }

    private val regularHeaderMarkers = listOf(
        "جلسات عادی",
        "جلسات اصلی",
        "جلسات رسمی",
        "جلسات ترم",
        "جلسات امروز",
        "همه جلسات",
        "لیست جلسات",
        "جلسات کلاس"
    ).map { PersianTextUtils.normalizePersianForMatch(it) }

    private val statusLeadingNoiseTokens = listOf(
        "ورود به جلسه", "ورود به کلاس", "ورود", "مشاهده جزئیات", "جزئیات"
    ).map { PersianTextUtils.normalizePersianForMatch(it) }

    fun parse(html: String): NodeRoomsParseResult {
        if (html.isBlank()) {
            return NodeRoomsParseResult.ParseError(
                messageFa = "پاسخ دریافتی از صفحه جلسات LMS خالی است.",
                diagnosticSummary = "طول HTML: 0"
            )
        }

        val doc = Jsoup.parse(html, LmsUrlPolicy.OFFICIAL_NODEROOMS_URL)
        val helper = LmsCalendarParser(extraAllowedHost = extraAllowedHost)

        if (helper.isExplicitLoginPage(doc)) {
            return NodeRoomsParseResult.SessionExpired(
                reasonFa = "صفحه دریافت‌شده صفحه ورود LMS است (نشست منقضی یا وارد نشده)."
            )
        }

        val detectedUser = LmsCalendarParser.extractUserDisplayName(doc)
        val outcome = parseDocument(doc)

        if (outcome.regularSessions.isNotEmpty() || outcome.supplementarySessions.isNotEmpty()) {
            return NodeRoomsParseResult.Success(
                regularSessions = outcome.regularSessions.sortedWith(
                    compareBy<NodeRoomSession> { it.startTimeMillis }.thenBy { it.sessionNumber }
                ),
                supplementarySessions = outcome.supplementarySessions.sortedWith(
                    compareBy<NodeRoomSession> { it.startTimeMillis }.thenBy { it.sessionNumber }
                ),
                userDisplayName = detectedUser,
                diagnostics = outcome.diagnostics
            )
        }

        if (helper.looksLikeLoggedOutCalendarShell(doc) && outcome.diagnostics.totalCandidateBlocks == 0) {
            return NodeRoomsParseResult.SessionExpired(
                reasonFa = "صفحه جلسات بدون نشست فعال باز شد. ورود مجدد لازم است."
            )
        }

        return NodeRoomsParseResult.ParseError(
            messageFa = "هیچ جلسه معتبری در صفحه noderooms شناسایی نشد.",
            diagnosticSummary = buildDiagnosticSummary(doc, detectedUser, outcome.diagnostics),
            diagnostics = outcome.diagnostics,
            userDisplayName = detectedUser
        )
    }

    /**
     * Parses a single noderooms session text line directly.
     * Returns null if course/session/date/start-time cannot be parsed reliably.
     * Never throws on unknown status text or unexpected punctuation.
     */
    internal fun parseSessionText(
        rawText: String,
        isSupplementary: Boolean = false,
        joinUrl: String? = null
    ): NodeRoomSession? {
        val cleaned = normalizeForNodeRoomMatch(rawText)
        if (cleaned.length < 15) return null
        if (isMenuNoiseText(cleaned) || containsTestRoomText(cleaned)) return null

        val match = SESSION_LINE_REGEX.matchEntire(cleaned) ?: return null
        val headerPart = cleanSpaces(match.groupValues[1])
        val sessionNumber = match.groupValues[2].toIntOrNull() ?: return null
        if (sessionNumber < 0) return null

        val day = match.groupValues[3].toIntOrNull() ?: return null
        val monthName = match.groupValues[4]
        val month = JalaliDateConverter.monthNumberFromPersianName(monthName) ?: return null
        val rawYear = match.groupValues[5].toIntOrNull() ?: return null
        val year = JalaliDateConverter.normalizeJalaliYear(rawYear) ?: return null
        if (!JalaliDateConverter.isValidJalaliDate(year, month, day)) return null

        val startHour = match.groupValues[6].toIntOrNull() ?: return null
        val startMin = match.groupValues[7].toIntOrNull() ?: return null
        if (startHour !in 0..23 || startMin !in 0..59) return null

        val startMillis = JalaliDateConverter.toTehranEpochMillis(year, month, day, startHour, startMin)
        val startText = String.format(Locale.US, "%02d:%02d", startHour, startMin)

        val endHourRaw = match.groupValues[8]
        val endMinRaw = match.groupValues[9]
        val (endMillis, endText) = if (endHourRaw.isNotEmpty() && endMinRaw.isNotEmpty()) {
            val eh = endHourRaw.toIntOrNull()
            val em = endMinRaw.toIntOrNull()
            if (eh == null || em == null || eh !in 0..23 || em !in 0..59) {
                return null
            }
            val candidateEnd = JalaliDateConverter.toTehranEpochMillis(year, month, day, eh, em)
            if (candidateEnd > startMillis) {
                candidateEnd to String.format(Locale.US, "%02d:%02d", eh, em)
            } else {
                0L to ""
            }
        } else {
            0L to ""
        }

        val rawTail = cleanSpaces(match.groupValues[10])
        val (state, rawStateLabel) = parseSessionState(rawTail)

        val (courseName, groupCode) = splitCourseAndGroup(headerPart)
        if (courseName.isBlank()) return null

        val title = "$headerPart-جلسه $sessionNumber"
        val dateLabel = extractDateLabel(rawText, day, monthName, rawYear)
        val normalizedHex = joinUrl?.let { LmsCalendarParser.extractNormalizedSessionHex(it) }
        val id = if (normalizedHex != null) {
            LmsCalendarParser.stableSessionIdFromHex(normalizedHex)
        } else {
            buildFallbackSessionId(
                isSupplementary = isSupplementary,
                courseName = courseName,
                groupCode = groupCode,
                sessionNumber = sessionNumber,
                jalaliDate = SimpleDateYmd(year, month, day),
                startText = startText,
                endText = endText
            )
        }

        return NodeRoomSession(
            id = id,
            courseName = courseName,
            groupCode = groupCode,
            sessionNumber = sessionNumber,
            title = title,
            jalaliDate = SimpleDateYmd(year, month, day),
            sourceDateLabel = dateLabel,
            startTimeMillis = startMillis,
            endTimeMillis = endMillis,
            startTimeText = startText,
            endTimeText = endText,
            state = state,
            rawStateText = rawStateLabel,
            isSupplementary = isSupplementary,
            joinUrl = joinUrl,
            normalizedHex = normalizedHex
        )
    }

    /**
     * Classifies noderooms status text safely.
     * Unknown values return [NodeRoomSessionState.UNKNOWN] (`isLive = false`).
     */
    internal fun parseSessionState(rawTail: String): Pair<NodeRoomSessionState, String> {
        val cleanedTail = stripLeadingActionWords(rawTail)
        val norm = PersianTextUtils.normalizePersianForMatch(cleanedTail)
        if (norm.isBlank()) {
            return NodeRoomSessionState.UNKNOWN to ""
        }

        return when {
            norm.contains("برگزار نشده") || norm.contains("برگزارنشده") ->
                NodeRoomSessionState.NOT_HELD to NodeRoomSessionState.NOT_HELD.labelFa

            norm.contains("فرانرسیده") || norm.contains("فرا نرسیده") ->
                NodeRoomSessionState.UPCOMING to NodeRoomSessionState.UPCOMING.labelFa

            norm.contains("زمان برگزاری") &&
                !norm.contains("پایان") &&
                !norm.contains("عدم") &&
                !norm.contains("خارج") &&
                !norm.contains("تغییر") &&
                !norm.contains("نامشخص") &&
                !norm.contains("نامعلوم") ->
                NodeRoomSessionState.LIVE_NOW to NodeRoomSessionState.LIVE_NOW.labelFa

            else -> NodeRoomSessionState.UNKNOWN to cleanedTail.take(60)
        }
    }

    private data class ParseOutcome(
        val regularSessions: List<NodeRoomSession>,
        val supplementarySessions: List<NodeRoomSession>,
        val diagnostics: NodeRoomsParseDiagnostics
    )

    private data class LinkResolution(
        val validUrl: String? = null,
        val normalizedHex: String? = null,
        val rejectedTestRoom: Boolean = false,
        val rejectedMenu: Boolean = false,
        val rejectedInvalidHref: Boolean = false
    )

    private fun parseDocument(doc: Document): ParseOutcome {
        val body = doc.body() ?: return ParseOutcome(emptyList(), emptyList(), NodeRoomsParseDiagnostics())

        val regularByKey = LinkedHashMap<String, NodeRoomSession>()
        val supplementaryByKey = LinkedHashMap<String, NodeRoomSession>()
        val hexLocation = HashMap<String, Boolean>() // hex -> isSupplementary

        var inSupplementarySection = false
        val elementSectionFlag = HashMap<Element, Boolean>()

        var totalCandidateBlocks = 0
        var unknownStateCount = 0
        var rejectedTestRoomCount = 0
        var rejectedMenuCount = 0
        var rejectedInvalidDateOrTimeCount = 0
        var rejectedInvalidHrefCount = 0
        var duplicateMergedCount = 0
        var firstRejectedSample = ""

        fun recordRejected(raw: String) {
            if (firstRejectedSample.isBlank()) {
                val sample = raw
                    .replace(Regex("[0-9a-fA-F]{16,}"), "<hex>")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(90)
                if (sample.isNotBlank()) {
                    firstRejectedSample = sample
                }
            }
        }

        val matchingElements = ArrayList<Element>()

        for (el in body.allElements) {
            val tag = el.tagName().lowercase(Locale.US)
            if (tag == "script" || tag == "style" || tag == "body" || tag == "html" ||
                tag == "nav" || tag == "header" || tag == "footer"
            ) {
                continue
            }
            if (el.closest("nav, header, footer") != null) continue

            // Track supplementary / regular section boundaries in document order
            if (isSectionHeaderElement(el, tag)) {
                val headerText = PersianTextUtils.normalizePersianForMatch(el.text())
                when {
                    supplementaryHeaderMarkers.any { headerText.contains(it) } -> {
                        inSupplementarySection = true
                    }
                    regularHeaderMarkers.any { headerText.contains(it) } -> {
                        inSupplementarySection = false
                    }
                }
            }

            if (tag in CANDIDATE_TAGS) {
                val normText = normalizeForNodeRoomMatch(el.text())
                if (normText.length in 15..360 && SESSION_LINE_REGEX.containsMatchIn(normText)) {
                    matchingElements.add(el)
                    elementSectionFlag[el] = resolveIsSupplementary(el, inSupplementarySection)
                }
            }
        }

        // Keep only innermost matching elements so wrapper divs/tables do not double-count
        val matchingSet = matchingElements.toHashSet()
        val leafCandidates = matchingElements.filter { el ->
            el.allElements.none { desc -> desc !== el && desc in matchingSet }
        }

        // Also count standalone rejected testroom/menu links outside candidate blocks
        val coveredLinks = HashSet<Element>()
        for (el in leafCandidates) {
            totalCandidateBlocks++
            val isSupplementary = elementSectionFlag[el] ?: false
            val anchors = if (el.tagName().equals("a", ignoreCase = true)) {
                listOf(el)
            } else {
                el.select("a[href]").toList()
            }
            coveredLinks.addAll(anchors)

            val linkResolution = resolveBestLink(anchors)
            if (linkResolution.rejectedTestRoom && linkResolution.validUrl == null) {
                rejectedTestRoomCount++
                recordRejected(el.text())
                continue
            }
            if (linkResolution.rejectedInvalidHref && linkResolution.validUrl == null) {
                rejectedInvalidHrefCount++
                recordRejected(el.text())
                continue
            }
            if (linkResolution.rejectedMenu && linkResolution.validUrl == null && anchors.isNotEmpty()) {
                val textIsMenu = isMenuNoiseText(el.text())
                if (textIsMenu) {
                    rejectedMenuCount++
                    recordRejected(el.text())
                    continue
                }
            }

            // If block text has trailing action link words, strip only for clean parsing
            val parsed = parseSessionText(
                rawText = el.text(),
                isSupplementary = isSupplementary,
                joinUrl = linkResolution.validUrl
            )
            if (parsed == null) {
                val cleanedText = normalizeForNodeRoomMatch(el.text())
                when {
                    containsTestRoomText(cleanedText) -> rejectedTestRoomCount++
                    isMenuNoiseText(cleanedText) -> rejectedMenuCount++
                    else -> rejectedInvalidDateOrTimeCount++
                }
                recordRejected(el.text())
                continue
            }

            if (parsed.state == NodeRoomSessionState.UNKNOWN) {
                unknownStateCount++
            }

            val hex = parsed.normalizedHex
            if (hex != null) {
                val existingBucketIsSupp = hexLocation[hex]
                val key = "hex:$hex"
                if (existingBucketIsSupp != null) {
                    val targetMap = if (existingBucketIsSupp) supplementaryByKey else regularByKey
                    val existing = targetMap[key]
                    if (existing != null) {
                        duplicateMergedCount++
                        targetMap[key] = mergeSessionKeepingBestLink(existing, parsed)
                        continue
                    }
                }
                val targetMap = if (isSupplementary) supplementaryByKey else regularByKey
                targetMap[key] = parsed
                hexLocation[hex] = isSupplementary
            } else {
                val targetMap = if (isSupplementary) supplementaryByKey else regularByKey
                val key = "meta:${parsed.id}"
                if (targetMap.containsKey(key)) {
                    duplicateMergedCount++
                }
                targetMap[key] = parsed
            }
        }

        // Count standalone testroom links so diagnostics remain accurate
        for (a in body.select("a[href]")) {
            if (a in coveredLinks) continue
            if (a.closest("nav, header, footer") != null) continue
            val href = a.attr("href").trim()
            if (href.contains("testroom", ignoreCase = true) || containsTestRoomText(a.text())) {
                rejectedTestRoomCount++
            }
        }

        return ParseOutcome(
            regularSessions = regularByKey.values.toList(),
            supplementarySessions = supplementaryByKey.values.toList(),
            diagnostics = NodeRoomsParseDiagnostics(
                totalCandidateBlocks = totalCandidateBlocks,
                regularSessionsCount = regularByKey.size,
                supplementarySessionsCount = supplementaryByKey.size,
                unknownStateCount = unknownStateCount,
                rejectedTestRoomCount = rejectedTestRoomCount,
                rejectedMenuCount = rejectedMenuCount,
                rejectedInvalidDateOrTimeCount = rejectedInvalidDateOrTimeCount,
                rejectedInvalidHrefCount = rejectedInvalidHrefCount,
                duplicateMergedCount = duplicateMergedCount,
                firstRejectedSample = firstRejectedSample
            )
        )
    }

    private fun resolveBestLink(anchors: List<Element>): LinkResolution {
        if (anchors.isEmpty()) return LinkResolution()

        var bestUrl: String? = null
        var bestHex: String? = null
        var bestIsJoinFast = false
        var sawTestRoom = false
        var sawMenu = false
        var sawInvalidHref = false

        for (a in anchors) {
            val href = a.attr("href").trim()
            if (href.isEmpty()) continue
            val text = cleanSpaces(a.text())

            if (href.contains("testroom", ignoreCase = true) || containsTestRoomText(text)) {
                sawTestRoom = true
                continue
            }

            val looksLikeJoin = LmsCalendarParser.ANY_SESSION_JOIN_HINT_REGEX.containsMatchIn(href)
            if (!looksLikeJoin && isMenuNoiseText(text)) {
                sawMenu = true
                continue
            }

            val candidateHref = if (
                href.startsWith("jaam/joinfuture/", ignoreCase = true) ||
                href.startsWith("jaam/joinfast/", ignoreCase = true)
            ) {
                "/$href"
            } else {
                href
            }

            val matchesRawJoin = LmsCalendarParser.RAW_SESSION_JOIN_REGEX.containsMatchIn(candidateHref)
            if (!matchesRawJoin) {
                if (looksLikeJoin) {
                    sawInvalidHref = true
                }
                continue
            }

            val safeUrl = LmsUrlPolicy.resolveCalendarLink(candidateHref, extraAllowedHost)
            val hex = safeUrl?.let { LmsCalendarParser.extractNormalizedSessionHex(it) }
            if (safeUrl == null || hex == null) {
                sawInvalidHref = true
                continue
            }

            val isJoinFast = LmsCalendarParser.isJoinFastUrl(safeUrl)
            if (bestUrl == null || isJoinFast || !bestIsJoinFast) {
                bestUrl = safeUrl
                bestHex = hex
                bestIsJoinFast = isJoinFast
            }
        }

        return LinkResolution(
            validUrl = bestUrl,
            normalizedHex = bestHex,
            rejectedTestRoom = sawTestRoom,
            rejectedMenu = sawMenu,
            rejectedInvalidHref = sawInvalidHref
        )
    }

    private fun mergeSessionKeepingBestLink(
        existing: NodeRoomSession,
        incoming: NodeRoomSession
    ): NodeRoomSession {
        val existingFast = existing.joinUrl?.let { LmsCalendarParser.isJoinFastUrl(it) } == true
        val incomingFast = incoming.joinUrl?.let { LmsCalendarParser.isJoinFastUrl(it) } == true
        return when {
            incomingFast -> incoming.copy(isSupplementary = existing.isSupplementary)
            existingFast -> existing
            incoming.joinUrl != null -> incoming.copy(isSupplementary = existing.isSupplementary)
            else -> existing
        }
    }

    private fun isSectionHeaderElement(el: Element, tag: String): Boolean {
        if (tag == "h1" || tag == "h2" || tag == "h3" || tag == "h4" || tag == "h5" || tag == "h6" ||
            tag == "legend" || tag == "caption" || tag == "summary" || tag == "th"
        ) {
            return el.text().length in 4..80
        }
        val own = el.ownText().trim()
        if (own.length in 4..60 && el.childrenSize() <= 1) {
            val norm = PersianTextUtils.normalizePersianForMatch(own)
            return supplementaryHeaderMarkers.any { norm.contains(it) } ||
                regularHeaderMarkers.any { norm.contains(it) }
        }
        return false
    }

    private fun resolveIsSupplementary(el: Element, docOrderFlag: Boolean): Boolean {
        var cur: Element? = el
        while (cur != null && !cur.tagName().equals("body", ignoreCase = true)) {
            val attrHint = PersianTextUtils.normalizePersianForMatch(
                "${cur.id()} ${cur.className()}"
            )
            if (attrHint.contains("supplement") || attrHint.contains("takmili") || attrHint.contains("تکمیلی")) {
                return true
            }
            cur = cur.parent()
        }
        return docOrderFlag
    }

    private fun splitCourseAndGroup(headerPart: String): Pair<String, String> {
        val cleaned = cleanSpaces(headerPart)
        // Rule 1: "... گروه 02" or "... گروه2"
        GROUP_WITH_NUMBER_REGEX.matchEntire(cleaned)?.let { m ->
            return cleanSpaces(m.groupValues[1]) to cleanSpaces(m.groupValues[2])
        }
        // Rule 2: "... گروه"
        GROUP_WORD_ONLY_REGEX.matchEntire(cleaned)?.let { m ->
            return cleanSpaces(m.groupValues[1]) to cleanSpaces(m.groupValues[2])
        }
        // Rule 3: "... 02" (2-3 digit group code)
        TWO_OR_THREE_DIGIT_GROUP_REGEX.matchEntire(cleaned)?.let { m ->
            return cleanSpaces(m.groupValues[1]) to cleanSpaces(m.groupValues[2])
        }
        // Rule 4: "... 2 1" (single-digit group following course number)
        SINGLE_DIGIT_AFTER_NUMBER_GROUP_REGEX.matchEntire(cleaned)?.let { m ->
            return cleanSpaces(m.groupValues[1]) to cleanSpaces(m.groupValues[2])
        }
        return cleaned to ""
    }

    private fun extractDateLabel(rawText: String, day: Int, monthName: String, rawYear: Int): String {
        val normalized = normalizeForNodeRoomMatch(rawText)
        val dateMatch = DATE_LABEL_REGEX.find(normalized)
        if (dateMatch != null) {
            return cleanSpaces(dateMatch.value)
        }
        return String.format(Locale.US, "%02d %s %02d", day, monthName, rawYear)
    }

    private fun stripLeadingActionWords(rawTail: String): String {
        var result = cleanSpaces(rawTail)
        for (noise in statusLeadingNoiseTokens) {
            val normResult = PersianTextUtils.normalizePersianForMatch(result)
            if (normResult == noise) {
                return ""
            }
        }
        // Remove trailing button labels such as "ورود به کلاس" / "ورود به جلسه" / "ورود"
        val trailingActionRegex = Regex(
            "\\s*(?:ورود\\s+به\\s+جلسه|ورود\\s+به\\s+کلاس|مشاهده\\s+جزئیات|ورود)$"
        )
        result = result.replace(trailingActionRegex, "").trim()
        return result
    }

    private fun containsTestRoomText(text: String): Boolean {
        val norm = PersianTextUtils.normalizePersianForMatch(text)
        return norm.contains("جلسه تست") || norm.contains("testroom") || norm.contains("test room")
    }

    private fun isMenuNoiseText(text: String): Boolean {
        val norm = PersianTextUtils.normalizePersianForMatch(text)
        if (norm.isBlank()) return true
        if (norm in menuBlacklistNormalized) return true
        if (norm.length <= 28 && menuBlacklistNormalized.any { key ->
                norm == key || norm.startsWith("$key ") || norm == "$key سامانه" || norm == "${key}ی سامانه"
            }
        ) {
            return true
        }
        return false
    }

    private fun buildDiagnosticSummary(
        doc: Document,
        detectedUser: String?,
        diag: NodeRoomsParseDiagnostics
    ): String {
        val samplePart = if (diag.firstRejectedSample.isNotBlank()) {
            " | نمونه ردشده: «${diag.firstRejectedSample}»"
        } else {
            ""
        }
        return "صفحه: «${doc.title().take(40)}» | کاندیدا: ${diag.totalCandidateBlocks} | " +
            "عادی: ${diag.regularSessionsCount} | تکمیلی: ${diag.supplementarySessionsCount} | " +
            "وضعیت نامشخص: ${diag.unknownStateCount} | " +
            "ردشده(تست/منو/تاریخ/لینک): ${diag.rejectedTestRoomCount}/${diag.rejectedMenuCount}/" +
            "${diag.rejectedInvalidDateOrTimeCount}/${diag.rejectedInvalidHrefCount} | " +
            "ادغام تکراری: ${diag.duplicateMergedCount} | کاربر: ${detectedUser ?: "نامشخص"}$samplePart"
    }

    /**
     * Normalizes Persian/Arabic digits, Arabic letter variants, colon variants,
     * ZWNJ/ZWSP/NBSP, bidi marks, diacritics, and repeated spaces while keeping «آ» intact.
     */
    internal fun normalizeForNodeRoomMatch(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in PersianTextUtils.toLatinDigits(input)) {
            when (ch) {
                '\u064A', '\u0649', '\u06D2', '\u06CC' -> sb.append('\u06CC') // ی
                '\u0643', '\u06A9' -> sb.append('\u06A9') // ک
                '\u0629' -> sb.append('\u0647') // ه
                '\u066B', '\u05C3', '\uFE55', '\uFF1A' -> sb.append(':') // colon variants
                '\u00A0', '\u200C', '\u200B', '\u202F' -> sb.append(' ') // NBSP, ZWNJ, ZWSP
                '\u200E', '\u200F', '\u202A', '\u202B', '\u202C', '\u202D', '\u202E', '\uFEFF', '\u0640' -> Unit
                in '\u064B'..'\u065F', '\u0670' -> Unit
                else -> sb.append(ch)
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    private fun buildFallbackSessionId(
        isSupplementary: Boolean,
        courseName: String,
        groupCode: String,
        sessionNumber: Int,
        jalaliDate: SimpleDateYmd,
        startText: String,
        endText: String
    ): String {
        val raw = listOf(
            if (isSupplementary) "supp" else "reg",
            PersianTextUtils.normalizePersianForMatch(courseName),
            PersianTextUtils.normalizePersianForMatch(groupCode),
            sessionNumber.toString(),
            "${jalaliDate.year}-${jalaliDate.month}-${jalaliDate.day}",
            startText,
            endText
        ).joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return "nr_" + digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun cleanSpaces(s: String): String = s.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()

    companion object {
        private const val MONTH_ALTERNATION =
            "فروردین|اردیبهشت|خرداد|تیر|مرداد|شهریور|مهر|ابان|آبان|اذر|آذر|دی|بهمن|اسفند"

        private val CANDIDATE_TAGS = setOf("a", "tr", "li", "div", "p", "article", "section")

        private val SESSION_LINE_REGEX = Regex(
            "^«?\\s*(.+?)\\s*[-–—−]\\s*جلسه\\s*:?\\s*(\\d+)\\s*»?" +
                "\\s+(\\d{1,2})\\s+($MONTH_ALTERNATION)(?:\\s*ماه)?\\s+(\\d{2}|\\d{4})" +
                "\\s+ساعت\\s*:?\\s*(\\d{1,2})\\s*:\\s*(\\d{2})" +
                "(?:\\s*(?:[-–—−~]|تا|to)\\s*(\\d{1,2})\\s*:\\s*(\\d{2}))?" +
                "(?:\\s+(.+))?$"
        )

        private val DATE_LABEL_REGEX = Regex(
            "(\\d{1,2})\\s+($MONTH_ALTERNATION)(?:\\s*ماه)?\\s+(\\d{2}|\\d{4})"
        )

        private val GROUP_WITH_NUMBER_REGEX = Regex("^(.+?)\\s+(گروه\\s*\\d{1,3})$")
        private val GROUP_WORD_ONLY_REGEX = Regex("^(.+?)\\s+(گروه)$")
        private val TWO_OR_THREE_DIGIT_GROUP_REGEX = Regex("^(.+?)\\s+(\\d{2,3})$")
        private val SINGLE_DIGIT_AFTER_NUMBER_GROUP_REGEX = Regex("^(.*\\d)\\s+(\\d)$")
    }
}
