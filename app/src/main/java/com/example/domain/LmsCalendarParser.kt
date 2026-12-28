package com.example.domain

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.security.MessageDigest
import java.util.Locale

sealed class CalendarParseResult {
    data class Success(
        val sessions: List<ClassSession>,
        val strategyUsed: String,
        val emptyDaysFound: Int = 0,
        val dayHeadersFound: Int = 0,
        val userDisplayName: String? = null,
        val diagnostics: CalendarParseDiagnostics = CalendarParseDiagnostics(
            dayHeadersCount = dayHeadersFound,
            emptyDaysCount = emptyDaysFound
        )
    ) : CalendarParseResult()

    data class SessionExpired(
        val reasonFa: String = "نشست کاربری در سامانه LMS فعال نیست."
    ) : CalendarParseResult()

    data class ParseError(
        val messageFa: String,
        val diagnosticSummary: String,
        val diagnostics: CalendarParseDiagnostics = CalendarParseDiagnostics(),
        val userDisplayName: String? = null,
        val hasNonEmptyDays: Boolean = false
    ) : CalendarParseResult()
}

/**
 * Strict University of Isfahan LMS calendar parser.
 *
 * A link is accepted as a real class session ONLY when ALL THREE conditions hold simultaneously:
 *   1. `href` strictly matches `/jaam/joinfuture/<32 hex chars>` or `/jaam/joinfast/<32 hex chars>(/<digits>)?`
 *      (resolved verbatim on lms3.ui.ac.ir).
 *   2. Anchor text strictly matches `<course> <group>-جلسه <N> » شروع از ساعت <HH:MM> در کلاس <room>` (optional opening `«`).
 *   3. A valid Persian Jalali day header (e.g. `یک‌شنبه - 6 دی ماه 1405`) precedes it.
 *
 * Handles only proven Unicode/typography normalizations (Arabic ي/ك, ZWNJ, invisible bidi marks,
 * Persian/Arabic-Indic digits, extra spaces, relative `jaam/joinfuture/` and `jaam/joinfast/` paths without leading slash).
 *
 * Stable session ID and deduplication are keyed strictly on the lowercased 32-char hex token
 * while keeping the matched `href` verbatim and preferring the latest `joinfast` URL.
 *
 * NO fallback strategies, NO fabricated dates/times, NO guessed `+90 minute` end times,
 * and NO silent «کلاسی نیست» when non-empty calendar days failed to parse.
 */
class LmsCalendarParser(
    @Suppress("UNUSED_PARAMETER")
    private val config: CalendarParserConfig = CalendarParserConfig(),
    private val extraAllowedHost: String = "",
    @Suppress("UNUSED_PARAMETER")
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val anySessionJoinHintRegex = ANY_SESSION_JOIN_HINT_REGEX

    // Condition 2: Exact live UI LMS session anchor text format (after normalizeForSessionMatch)
    // Real LMS omits opening « and sends: `<course> <group>-جلسه <N> » شروع از ساعت <HH:MM> در کلاس <room>`
    private val exactSessionTextRegex = Regex(
        "^«?\\s*([^»]+?[-–—]\\s*جلسه\\s*\\d+[^»]*?)\\s*»\\s*شروع\\s+از\\s+ساعت\\s*:?\\s*(\\d{1,2})\\s*:\\s*(\\d{2})\\s+در\\s+کلاس\\s*:?\\s*.+$"
    )

    // Optional explicit end time range ONLY if literally written inside the anchor text
    private val explicitRangeRegex = Regex(
        "(\\d{1,2})\\s*:\\s*(\\d{2})\\s*(?:[-–—~]|تا|to)\\s*(\\d{1,2})\\s*:\\s*(\\d{2})"
    )

    private val emptyDayNormalized = PersianTextUtils.normalizePersianForMatch(
        "هیچ رخداد آنلاینی در این روز یافت نشد"
    )

    private val menuBlacklistNormalized = listOf(
        "خروج", "اطلاعیه", "راهنما", "پشتیبانی", "پروفایل", "صفحه اصلی", "داشبورد",
        "تنظیمات", "دروس من", "درس های من", "تقویم", "پیام ها", "اعلان ها",
        "تغییر رمز", "تماس با ما", "پرسش های متداول", "بازگشت", "جلسه تست", "logout", "help"
    ).map { PersianTextUtils.normalizePersianForMatch(it) }

    fun parse(html: String): CalendarParseResult {
        if (html.isBlank()) {
            return CalendarParseResult.ParseError(
                messageFa = "پاسخ دریافتی از تقویم LMS خالی است.",
                diagnosticSummary = "طول HTML: 0"
            )
        }

        val doc = Jsoup.parse(html, LmsUrlPolicy.OFFICIAL_CALENDAR_URL)

        if (isExplicitLoginPage(doc)) {
            return CalendarParseResult.SessionExpired(
                reasonFa = "صفحه دریافت‌شده صفحه ورود LMS است (نشست منقضی یا وارد نشده)."
            )
        }

        val detectedUser = extractUserDisplayName(doc)
        val outcome = parseStrictUiLmsCalendar(doc)
        val diag = outcome.diagnostics

        if (outcome.sessions.isNotEmpty()) {
            return CalendarParseResult.Success(
                sessions = outcome.sessions.sortedBy { it.startTimeMillis },
                strategyUsed = "ui-lms-jaam-strict",
                emptyDaysFound = diag.emptyDaysCount,
                dayHeadersFound = diag.dayHeadersCount,
                userDisplayName = detectedUser,
                diagnostics = diag
            )
        }

        val hasNonEmptyDays = diag.dayHeadersCount > 0 && diag.emptyDaysCount < diag.dayHeadersCount
        val hasCandidateSignals = diag.joinFutureHrefCount > 0 || diag.sessionTextPatternCount > 0

        // Return "empty calendar" ONLY when ALL displayed days are genuinely empty with zero session candidates
        if (diag.emptyDaysCount > 0 && !hasNonEmptyDays && !hasCandidateSignals) {
            return CalendarParseResult.Success(
                sessions = emptyList(),
                strategyUsed = "ui-lms-empty-calendar",
                emptyDaysFound = diag.emptyDaysCount,
                dayHeadersFound = diag.dayHeadersCount,
                userDisplayName = detectedUser,
                diagnostics = diag
            )
        }

        // Honest failure when calendar clearly has non-empty days or session candidates that did not parse
        if (hasNonEmptyDays || hasCandidateSignals) {
            val summary = buildDiagnosticSummary(doc, detectedUser, diag)
            return CalendarParseResult.ParseError(
                messageFa = "تقویم خوانده شد ولی جلسات شناخته نشدند.",
                diagnosticSummary = summary,
                diagnostics = diag,
                userDisplayName = detectedUser,
                hasNonEmptyDays = hasNonEmptyDays
            )
        }

        // Real UI LMS behavior: /pages/calendar/ opens without redirecting even when logged out
        if (looksLikeLoggedOutCalendarShell(doc)) {
            return CalendarParseResult.SessionExpired(
                reasonFa = "صفحه تقویم بدون نشست فعال باز شد. ورود مجدد از داشبورد لازم است."
            )
        }

        return CalendarParseResult.ParseError(
            messageFa = "هیچ جلسه واقعی با الگوی رسمی تقویم دانشگاه اصفهان پیدا نشد.",
            diagnosticSummary = buildDiagnosticSummary(doc, detectedUser, diag),
            diagnostics = diag,
            userDisplayName = detectedUser,
            hasNonEmptyDays = false
        )
    }

    private fun buildDiagnosticSummary(
        doc: Document,
        detectedUser: String?,
        diag: CalendarParseDiagnostics
    ): String {
        val wpInitCount = doc.select("a.wp_init").size
        val titleSafe = doc.title().take(40)
        val samplePart = if (diag.firstRejectedSample.isNotBlank()) {
            " | نمونه ردشده: «${diag.firstRejectedSample}»"
        } else {
            ""
        }
        return "عنوان: «$titleSafe» | لینک‌ها: ${diag.totalLinksCount} | wp_init: $wpInitCount | " +
            "joinfuture/joinfast: ${diag.joinFutureHrefCount} | متن هم‌قالب: ${diag.sessionTextPatternCount} | " +
            "ردشده(href/متن/روز): ${diag.rejectedInvalidHrefCount}/${diag.rejectedInvalidTextCount}/${diag.rejectedNoDayHeaderCount} | " +
            "سربرگ روز: ${diag.dayHeadersCount} | روز خالی: ${diag.emptyDaysCount} | کاربر: ${detectedUser ?: "نامشخص"}$samplePart"
    }

    private data class UiParseOutcome(
        val sessions: List<ClassSession>,
        val diagnostics: CalendarParseDiagnostics
    )

    private fun parseStrictUiLmsCalendar(doc: Document): UiParseOutcome {
        val body = doc.body()
        val sessionsByHex = LinkedHashMap<String, ClassSession>()
        var currentDay: SimpleDateYmd? = null
        var currentDayLabel = ""
        var dayHeadersCount = 0
        var emptyDaysCount = 0
        var totalLinksCount = 0
        var joinFutureHrefCount = 0
        var sessionTextPatternCount = 0
        var rejectedInvalidHrefCount = 0
        var rejectedInvalidTextCount = 0
        var rejectedNoDayHeaderCount = 0
        var firstRejectedSample = ""
        val seenEmptyElements = HashSet<Element>()

        fun recordRejectedSample(href: String, text: String) {
            if (firstRejectedSample.isBlank()) {
                val cleanHref = href.trim()
                val cleanText = text.trim()
                val combined = buildString {
                    if (cleanHref.isNotEmpty()) {
                        append("href=")
                        append(cleanHref)
                        if (cleanText.isNotEmpty()) {
                            append(" | ")
                        }
                    }
                    append(cleanText)
                }
                val cleaned = sanitizeRejectedSample(combined)
                if (cleaned.isNotBlank()) {
                    firstRejectedSample = cleaned
                }
            }
        }

        for (el in body.allElements) {
            val tag = el.tagName().lowercase()
            if (tag == "script" || tag == "style" || tag == "body" || tag == "html" || tag == "nav" || tag == "header") {
                continue
            }
            // Skip any element sitting inside navigation, header, or footer menus
            if (el.closest("nav, header, footer") != null) continue

            val hasNestedSessionLink = el.select("a[href]").any {
                anySessionJoinHintRegex.containsMatchIn(it.attr("href"))
            }

            // Track valid Persian Jalali day headers in exact document order
            if (tag != "a") {
                val ownText = el.ownText().trim()
                val headerCandidate = when {
                    ownText.length in 6..90 -> ownText
                    !hasNestedSessionLink && el.text().length in 6..90 -> el.text().trim()
                    else -> ""
                }
                if (headerCandidate.isNotEmpty()) {
                    val parsedHeaderDate = JalaliDateConverter.parseJalaliHeaderDate(headerCandidate)
                    if (parsedHeaderDate != null && currentDay != parsedHeaderDate) {
                        currentDay = parsedHeaderDate
                        currentDayLabel = cleanSpaces(headerCandidate)
                        dayHeadersCount++
                    }
                }
            }

            // Track explicit empty-day markers
            if (!hasNestedSessionLink && el.childrenSize() <= 2 && !seenEmptyElements.contains(el)) {
                val normText = PersianTextUtils.normalizePersianForMatch(el.text())
                if (normText.contains(emptyDayNormalized) && normText.length < 180) {
                    var parentAlreadyCounted = false
                    var p = el.parent()
                    while (p != null) {
                        if (seenEmptyElements.contains(p)) {
                            parentAlreadyCounted = true
                            break
                        }
                        p = p.parent()
                    }
                    if (!parentAlreadyCounted) {
                        seenEmptyElements.add(el)
                        emptyDaysCount++
                    }
                }
            }

            if (tag != "a") continue
            val href = el.attr("href").trim()
            if (href.isEmpty()) continue
            totalLinksCount++

            val linkText = cleanSpaces(el.text())
            val matchReadyText = normalizeForSessionMatch(linkText)
            val textMatch = exactSessionTextRegex.matchEntire(matchReadyText)
            val looksLikeSessionJoinHref = anySessionJoinHintRegex.containsMatchIn(href)

            if (looksLikeSessionJoinHref) {
                joinFutureHrefCount++
            }
            if (textMatch != null) {
                sessionTextPatternCount++
            }

            // Ignore obvious menu/navigation links cleanly unless they carry a joinfuture/joinfast href
            if (!looksLikeSessionJoinHref && textMatch == null && isMenuNoiseText(linkText)) {
                continue
            }

            // --- Condition 1: href MUST strictly match /jaam/joinfuture/<32hex> or /jaam/joinfast/<32hex>(/<digits>)? on lms3.ui.ac.ir ---
            val candidateHref = if (
                href.startsWith("jaam/joinfuture/", ignoreCase = true) ||
                href.startsWith("jaam/joinfast/", ignoreCase = true)
            ) {
                "/$href"
            } else {
                href
            }
            val matchesRawJoin = RAW_SESSION_JOIN_REGEX.containsMatchIn(candidateHref)
            val safeUrl = if (matchesRawJoin) {
                LmsUrlPolicy.resolveCalendarLink(candidateHref, extraAllowedHost)
            } else {
                null
            }
            val normalizedHex = safeUrl?.let { extractNormalizedSessionHex(it) }
            val validHref = safeUrl != null && normalizedHex != null

            if (!validHref) {
                if (looksLikeSessionJoinHref || textMatch != null) {
                    rejectedInvalidHrefCount++
                    recordRejectedSample(candidateHref, linkText)
                }
                continue
            }

            val existing = sessionsByHex[normalizedHex]
            val newIsJoinFast = isJoinFastUrl(safeUrl)
            if (existing != null && !newIsJoinFast) {
                continue
            }

            // --- Condition 2: text MUST strictly match «<course>-جلسه N » شروع از ساعت HH:MM در کلاس ... ---
            if (textMatch == null || isMenuNoiseText(linkText)) {
                rejectedInvalidTextCount++
                recordRejectedSample(safeUrl, linkText)
                continue
            }

            val title = cleanSpaces(textMatch.groupValues[1])
            if (title.isBlank() || isMenuNoiseText(title)) {
                rejectedInvalidTextCount++
                recordRejectedSample(safeUrl, linkText)
                continue
            }

            val startHour = textMatch.groupValues[2].toIntOrNull()
            val startMinute = textMatch.groupValues[3].toIntOrNull()
            if (startHour == null || startMinute == null || startHour !in 0..23 || startMinute !in 0..59) {
                rejectedInvalidTextCount++
                recordRejectedSample(safeUrl, linkText)
                continue
            }

            // --- Condition 3: valid Jalali day header MUST precede this session ---
            val resolvedDate = currentDay
            if (resolvedDate == null) {
                rejectedNoDayHeaderCount++
                recordRejectedSample(safeUrl, linkText)
                continue
            }
            val dateLabel = currentDayLabel.ifBlank {
                "${resolvedDate.day} ${JalaliDateConverter.monthName(resolvedDate.month)} ${resolvedDate.year}"
            }

            val startMillis = JalaliDateConverter.toTehranEpochMillis(
                resolvedDate.year, resolvedDate.month, resolvedDate.day, startHour, startMinute
            )

            // End time is ONLY set if literally stated as a range in the anchor text; otherwise 0L (unknown)
            val explicitRange = explicitRangeRegex.find(matchReadyText)
            val endMillis = if (explicitRange != null) {
                val eh = explicitRange.groupValues[3].toIntOrNull()
                val em = explicitRange.groupValues[4].toIntOrNull()
                if (eh != null && em != null && eh in 0..23 && em in 0..59) {
                    val candidate = JalaliDateConverter.toTehranEpochMillis(
                        resolvedDate.year, resolvedDate.month, resolvedDate.day, eh, em
                    )
                    if (candidate > startMillis) candidate else 0L
                } else {
                    0L
                }
            } else {
                0L
            }

            sessionsByHex[normalizedHex] = ClassSession(
                id = stableSessionIdFromHex(normalizedHex),
                title = title,
                startTimeMillis = startMillis,
                endTimeMillis = endMillis,
                joinUrl = safeUrl,
                sourceDateLabel = dateLabel,
                status = SessionStatus.SCHEDULED
            )
        }

        // Fallback sample for honest diagnostics when non-empty days exist outside nav/header/footer
        // and no joinfuture/joinfast/pattern link was hit (e.g., LMS changed markup).
        if (sessionsByHex.isEmpty() && firstRejectedSample.isBlank() && dayHeadersCount > emptyDaysCount) {
            val nonEmptyCandidate = body.select("a[href]").firstOrNull { a ->
                a.closest("nav, header, footer") == null &&
                    a.attr("href").trim().isNotEmpty() &&
                    !isMenuNoiseText(cleanSpaces(a.text())) &&
                    cleanSpaces(a.text()).length >= 4
            }
            if (nonEmptyCandidate != null) {
                recordRejectedSample(nonEmptyCandidate.attr("href"), nonEmptyCandidate.text())
            }
        }

        return UiParseOutcome(
            sessions = sessionsByHex.values.toList(),
            diagnostics = CalendarParseDiagnostics(
                dayHeadersCount = dayHeadersCount,
                emptyDaysCount = emptyDaysCount,
                totalLinksCount = totalLinksCount,
                joinFutureHrefCount = joinFutureHrefCount,
                sessionTextPatternCount = sessionTextPatternCount,
                rejectedInvalidHrefCount = rejectedInvalidHrefCount,
                rejectedInvalidTextCount = rejectedInvalidTextCount,
                rejectedNoDayHeaderCount = rejectedNoDayHeaderCount,
                firstRejectedSample = firstRejectedSample
            )
        )
    }

    /**
     * Normalizes proven Unicode/typography variants inside session anchor text while preserving
     * Persian letters such as «آ», guillemets «», and structure words for strict matching.
     */
    internal fun normalizeForSessionMatch(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in PersianTextUtils.toLatinDigits(input)) {
            when (ch) {
                '\u064A', '\u0649', '\u06D2', '\u06CC' -> sb.append('\u06CC') // ی
                '\u0643', '\u06A9' -> sb.append('\u06A9') // ک
                '\u0629' -> sb.append('\u0647') // ه
                '\u066B', '\u05C3', '\uFE55', '\uFF1A' -> sb.append(':') // ٫ / colon variants
                '\u00A0', '\u200C', '\u200B', '\u202F' -> sb.append(' ') // NBSP, ZWNJ, ZWSP
                '\u200E', '\u200F', '\u202A', '\u202B', '\u202C', '\u202D', '\u202E', '\uFEFF', '\u0640' -> Unit // bidi/BOM/tatweel
                in '\u064B'..'\u065F', '\u0670' -> Unit // Arabic diacritics
                else -> sb.append(ch)
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Strips tokens, emails, long numeric IDs, and bidi characters from a rejected sample before
     * placing it into the copyable diagnostic snapshot.
     */
    internal fun sanitizeRejectedSample(raw: String): String {
        return normalizeForSessionMatch(raw)
            .replace(Regex("[0-9a-fA-F]{16,}"), "<hex>")
            .replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "<email>")
            .replace(Regex("\\d{7,}"), "***")
            .take(160)
            .trim()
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

    internal fun isExplicitLoginPage(doc: Document): Boolean {
        val hasPasswordInput = doc.select("input[type=password]").isNotEmpty()
        if (!hasPasswordInput) return false
        val hasLoginForm = doc.select("form").any { it.select("input[type=password]").isNotEmpty() }
        if (hasLoginForm) return true
        val norm = PersianTextUtils.normalizePersianForMatch(doc.title() + " " + doc.body().text().take(800))
        return listOf("ورود به سامانه", "نام کاربری", "رمز عبور", "login", "sign in")
            .any { norm.contains(PersianTextUtils.normalizePersianForMatch(it)) }
    }

    internal fun looksLikeLoggedOutCalendarShell(doc: Document): Boolean {
        val bodyText = PersianTextUtils.normalizePersianForMatch(doc.body().text())
        val hasLogoutIndicator = listOf("خروج", "logout", "sign out", "پروفایل", "نام کاربری شما")
            .any { bodyText.contains(PersianTextUtils.normalizePersianForMatch(it)) }
        val hasLoginLink = doc.select("a[href*='login'], button:contains(ورود)").isNotEmpty() ||
            bodyText.contains(PersianTextUtils.normalizePersianForMatch("ورود به سامانه")) ||
            bodyText.contains(PersianTextUtils.normalizePersianForMatch("ابتدا وارد شوید"))
        return !hasLogoutIndicator && (hasLoginLink || bodyText.length < 400)
    }

    companion object {
        private const val JOIN_PATH_PATTERN =
            "jaam/(?:(joinfuture)/([0-9a-fA-F]{32})|(joinfast)/([0-9a-fA-F]{32})(?:/\\d+)?)(?:/?\$|[?#])"

        val SESSION_JOIN_URL_REGEX = Regex(
            "^https://lms3\\.ui\\.ac\\.ir/$JOIN_PATH_PATTERN",
            RegexOption.IGNORE_CASE
        )

        val RAW_SESSION_JOIN_REGEX = Regex(
            "(?:^|/)$JOIN_PATH_PATTERN",
            RegexOption.IGNORE_CASE
        )

        val ANY_SESSION_JOIN_HINT_REGEX = Regex(
            "joinfuture|joinfast",
            RegexOption.IGNORE_CASE
        )

        /**
         * Extracts and lowercases the 32-char hex token from a strict lms3.ui.ac.ir
         * `joinfuture` or `joinfast` URL, or returns null if invalid.
         */
        fun extractNormalizedSessionHex(url: String): String? {
            val match = SESSION_JOIN_URL_REGEX.find(url) ?: return null
            val hex = match.groupValues[2].ifEmpty { match.groupValues[4] }
            return hex.takeIf { it.length == 32 }?.lowercase(Locale.US)
        }

        /**
         * Returns true when [url] is a strict lms3.ui.ac.ir `joinfast` link.
         */
        fun isJoinFastUrl(url: String): Boolean {
            val match = SESSION_JOIN_URL_REGEX.find(url) ?: return false
            return match.groupValues[3].equals("joinfast", ignoreCase = true)
        }

        /**
         * Builds a stable session ID strictly from the lowercased 32-char hex token
         * so changes between joinfuture/joinfast, trailing numeric segment, or hex casing
         * never alter the session ID.
         */
        fun stableSessionIdFromHex(normalizedHex: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(normalizedHex.lowercase(Locale.US).toByteArray(Charsets.UTF_8))
            return "cls_" + digest.take(8).joinToString("") { "%02x".format(it) }
        }

        private val USER_NAME_SELECTORS = listOf(
            ".user-name", ".username", ".usermenu .usertext", ".profile-name",
            "header .name", "a[href*='profile']"
        )

        /**
         * Best-effort extraction of the logged-in user's display name (e.g. «باقی - علی»)
         * to confirm authenticated LMS dashboard/calendar pages without storing credentials.
         */
        fun extractUserDisplayName(doc: Document): String? {
            for (sel in USER_NAME_SELECTORS) {
                val el = doc.selectFirst(sel) ?: continue
                val txt = el.text().replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()
                if (txt.length in 3..60 && !txt.contains("ورود") && !txt.contains("خروج") && !txt.contains("پروفایل")) {
                    return txt
                }
            }
            return null
        }
    }

    private fun cleanSpaces(s: String): String = s.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()
}
