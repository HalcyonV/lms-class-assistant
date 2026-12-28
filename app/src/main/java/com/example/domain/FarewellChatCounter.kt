package com.example.domain

import com.example.data.LocalRepository

/**
 * Result produced by [FarewellChatCounter] when evaluating a chat message.
 */
sealed class FarewellTriggerDecision {
    data class Send(
        val text: String,
        val distinctSenderCount: Int,
        val matchedKeyword: String,
        val reason: String
    ) : FarewellTriggerDecision()

    data class NeedsConfirmation(
        val text: String,
        val distinctSenderCount: Int,
        val matchedKeyword: String,
        val reason: String
    ) : FarewellTriggerDecision()

    data class Counted(
        val distinctSenderCount: Int,
        val requiredCount: Int,
        val matchedKeyword: String,
        val senderKey: String
    ) : FarewellTriggerDecision()

    data class DuplicateBlocked(
        val reason: String
    ) : FarewellTriggerDecision()

    data class Ignored(
        val reason: String
    ) : FarewellTriggerDecision()
}

/**
 * Sliding-window farewell chat filter and distinct-sender counter built on top of
 * the Stage 1 [FarewellSettings] model.
 *
 * Rules enforced:
 * - Ignores pre-join messages (`isPreJoin == true` or `receivedAtMillis < joinedAtMillis`),
 *   the current user's own messages (`isSelf == true`), instructor/teacher messages
 *   (`isInstructor == true`), and long messages with more than [MAX_FAREWELL_WORDS] (6) words.
 * - Normalizes Persian text (ي/ی, ك/ک, ة/ه, ZWNJ, extra spaces, diacritics, punctuation)
 *   before matching keywords: «خسته نباشید», «خداقوت», «خدا قوت», «ممنون استاد».
 * - Counts each distinct sender at most once inside the active sliding window.
 * - Prunes entries older than `settings.windowMillis` so spread-out messages never accumulate.
 * - Suppresses future triggers once farewell is sent (automatically, confirmed, or manually by user).
 */
class FarewellChatCounter(
    initialFarewellSent: Boolean = false,
    initialJoinedAtMillis: Long? = null
) {
    companion object {
        const val MAX_FAREWELL_WORDS = 6
        const val MAX_MESSAGE_LENGTH = 500

        val FAREWELL_KEYWORDS: List<String> = listOf(
            "خسته نباشید",
            "خداقوت",
            "خدا قوت",
            "ممنون استاد"
        )

        private val NORMALIZED_KEYWORDS: List<Pair<String, String>> = FAREWELL_KEYWORDS.map { raw ->
            raw to PersianTextUtils.normalizePersianForMatch(raw)
        }

        /**
         * Normalizes [rawText] for Persian matching using [PersianTextUtils.normalizePersianForMatch].
         */
        fun normalizeText(rawText: String): String =
            PersianTextUtils.normalizePersianForMatch(rawText)

        /**
         * Counts normalized words (space-separated tokens after Persian normalization),
         * capping input at [MAX_MESSAGE_LENGTH] characters.
         */
        fun countWords(rawText: String): Int {
            if (rawText.isBlank()) return 0
            val bounded = if (rawText.length > MAX_MESSAGE_LENGTH) rawText.take(MAX_MESSAGE_LENGTH) else rawText
            return PersianTextUtils.countWordsForMatch(bounded)
        }

        /**
         * Returns the matched keyword (canonical form) if [rawText] contains a farewell keyword
         * and is not longer than [MAX_FAREWELL_WORDS] words; otherwise returns `null`.
         */
        fun findMatchingKeyword(rawText: String): String? {
            val normalized = normalizeText(rawText)
            if (normalized.isEmpty()) return null
            val wordCount = normalized.split(' ').count { it.isNotBlank() }
            if (wordCount > MAX_FAREWELL_WORDS) return null
            return NORMALIZED_KEYWORDS.firstOrNull { (_, normKeyword) ->
                normalized.contains(normKeyword)
            }?.first
        }

        /**
         * Returns true when a message sent directly by the user counts as a manual farewell
         * (either matches the user's configured farewell text or any known farewell keyword).
         */
        fun isManualFarewellText(rawText: String, settings: FarewellSettings): Boolean {
            val normalized = normalizeText(rawText)
            if (normalized.isEmpty()) return false
            val normalizedCustom = normalizeText(settings.sanitizedMessageText)
            if (normalizedCustom.isNotEmpty() && normalized.contains(normalizedCustom)) {
                return true
            }
            return NORMALIZED_KEYWORDS.any { (_, normKeyword) ->
                normalized.contains(normKeyword)
            }
        }
    }

    private val lock = Any()
    private val senderTimestamps = LinkedHashMap<String, Long>()
    private val seenMessageIds = LinkedHashSet<String>()

    @Volatile
    private var farewellSent: Boolean = initialFarewellSent

    @Volatile
    private var confirmationPending: Boolean = false

    @Volatile
    private var joinedAtMillis: Long? = initialJoinedAtMillis

    fun isFarewellSent(): Boolean = farewellSent
    fun isConfirmationPending(): Boolean = confirmationPending

    fun markSessionJoined(atMillis: Long) = synchronized(lock) {
        joinedAtMillis = atMillis
    }

    fun restoreFarewellSent(alreadySent: Boolean) = synchronized(lock) {
        if (alreadySent) {
            farewellSent = true
            confirmationPending = false
        }
    }

    fun onConfirmationApproved(): Boolean = synchronized(lock) {
        if (farewellSent) {
            confirmationPending = false
            return false
        }
        farewellSent = true
        confirmationPending = false
        return true
    }

    fun onConfirmationDeclined() = synchronized(lock) {
        confirmationPending = false
    }

    /**
     * Releases the pending flag when a confirmation was deferred/not shown so subsequent
     * qualifying messages can trigger confirmation cleanly without deadlock.
     */
    fun onConfirmationDeferred() = synchronized(lock) {
        confirmationPending = false
    }

    fun rollbackUnsent() = synchronized(lock) {
        farewellSent = false
        confirmationPending = false
    }

    /**
     * Records a message manually sent by the user.
     * If it is a farewell message, marks farewell as sent immediately so automatic
     * or confirmation flows will not send a second farewell.
     */
    fun onUserSentMessage(text: String, settings: FarewellSettings): Boolean = synchronized(lock) {
        if (isManualFarewellText(text, settings)) {
            farewellSent = true
            confirmationPending = false
            return true
        }
        return false
    }

    /**
     * Convenience helper that evaluates a user's manual message and durably persists
     * the Stage 1 farewell-sent flag when it matches.
     */
    suspend fun recordUserSentMessageDurable(
        repository: LocalRepository,
        session: ClassSession,
        text: String,
        settings: FarewellSettings,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val matched = onUserSentMessage(text, settings)
        if (matched) {
            repository.markFarewellSentDurable(session, nowMillis = nowMillis)
        }
        return matched
    }

    /**
     * Returns the number of distinct qualifying senders inside the sliding window at [nowMillis].
     */
    fun currentDistinctCount(nowMillis: Long, windowMillis: Long): Int = synchronized(lock) {
        pruneExpiredLocked(nowMillis, windowMillis)
        senderTimestamps.size
    }

    /**
     * Evaluates a received chat message against Stage 2 filter rules and Stage 1 [settings].
     */
    fun onChatMessageReceived(
        messageId: String?,
        senderId: String?,
        senderName: String,
        text: String,
        receivedAtMillis: Long,
        isSelf: Boolean,
        isInstructor: Boolean,
        isPreJoin: Boolean = false,
        settings: FarewellSettings = FarewellSettings()
    ): FarewellTriggerDecision = synchronized(lock) {
        if (isPreJoin) {
            return FarewellTriggerDecision.Ignored("پیام قبل از ورود به جلسه نادیده گرفته شد")
        }
        val joinTime = joinedAtMillis
        if (joinTime != null && receivedAtMillis < joinTime) {
            return FarewellTriggerDecision.Ignored("پیام پیش از زمان اتصال به جلسه نادیده گرفته شد")
        }

        if (isSelf) {
            // If DOM reports our own farewell message, suppress future automated duplicates
            if (isManualFarewellText(text, settings)) {
                farewellSent = true
                confirmationPending = false
            }
            return FarewellTriggerDecision.Ignored("پیام خود کاربر در شمارش لحاظ نمی‌شود")
        }

        if (isInstructor) {
            return FarewellTriggerDecision.Ignored("پیام استاد/مدرس در شمارش لحاظ نمی‌شود")
        }

        if (!messageId.isNullOrBlank() && !seenMessageIds.add(messageId.trim())) {
            return FarewellTriggerDecision.Ignored("شناسه پیام تکراری نادیده گرفته شد")
        }

        if (text.length > MAX_MESSAGE_LENGTH) {
            return FarewellTriggerDecision.Ignored("پیام بسیار طولانی (بیش از ۵۰۰ کاراکتر) نادیده گرفته شد")
        }
        val normalizedText = normalizeText(text)
        if (normalizedText.isEmpty()) {
            return FarewellTriggerDecision.Ignored("پیام خالی نادیده گرفته شد")
        }

        // Ignore echoed text matching our exact custom farewell text if longer than standard or standalone
        val wordCount = normalizedText.split(' ').count { it.isNotBlank() }
        if (wordCount > MAX_FAREWELL_WORDS) {
            return FarewellTriggerDecision.Ignored("پیام طولانی (بیش از ۶ کلمه) در شمارش لحاظ نمی‌شود")
        }

        val matchedKeyword = findMatchingKeyword(text)
            ?: return FarewellTriggerDecision.Ignored("عبارت خداحافظی در پیام یافت نشد")

        val senderKey = resolveSenderKey(senderId, senderName)
            ?: return FarewellTriggerDecision.Ignored("فرستنده پیام قابل شناسایی نیست")

        if (farewellSent) {
            return FarewellTriggerDecision.DuplicateBlocked("خداحافظی قبلاً برای این جلسه ارسال شده است")
        }

        if (settings.mode == ChatMessageMode.OFF) {
            return FarewellTriggerDecision.Ignored("ارسال خداحافظی در تنظیمات خاموش است")
        }

        val windowMillis = settings.windowMillis
        val requiredCount = settings.sanitizedRequiredDistinctSenders

        pruneExpiredLocked(receivedAtMillis, windowMillis)

        // One person counts only once within the active window (do not refresh existing active entry)
        if (!senderTimestamps.containsKey(senderKey)) {
            senderTimestamps[senderKey] = receivedAtMillis
        }

        val distinctCount = senderTimestamps.size
        if (distinctCount < requiredCount) {
            return FarewellTriggerDecision.Counted(
                distinctSenderCount = distinctCount,
                requiredCount = requiredCount,
                matchedKeyword = matchedKeyword,
                senderKey = senderKey
            )
        }

        return when (settings.mode) {
            ChatMessageMode.AUTO -> {
                farewellSent = true
                confirmationPending = false
                FarewellTriggerDecision.Send(
                    text = settings.sanitizedMessageText,
                    distinctSenderCount = distinctCount,
                    matchedKeyword = matchedKeyword,
                    reason = "تکمیل حد نصاب (${PersianTextUtils.toPersianDigits(distinctCount.toString())} از ${PersianTextUtils.toPersianDigits(requiredCount.toString())} نفر) در بازه ${PersianTextUtils.toPersianDigits(settings.sanitizedWindowSeconds.toString())} ثانیه"
                )
            }
            ChatMessageMode.CONFIRM -> {
                if (confirmationPending) {
                    // Keep counting new distinct senders visibly while confirmation is queued/open
                    FarewellTriggerDecision.Counted(
                        distinctSenderCount = distinctCount,
                        requiredCount = requiredCount,
                        matchedKeyword = matchedKeyword,
                        senderKey = senderKey
                    )
                } else {
                    confirmationPending = true
                    FarewellTriggerDecision.NeedsConfirmation(
                        text = settings.sanitizedMessageText,
                        distinctSenderCount = distinctCount,
                        matchedKeyword = matchedKeyword,
                        reason = "تکمیل حد نصاب (${PersianTextUtils.toPersianDigits(distinctCount.toString())} از ${PersianTextUtils.toPersianDigits(requiredCount.toString())} نفر) در بازه ${PersianTextUtils.toPersianDigits(settings.sanitizedWindowSeconds.toString())} ثانیه"
                    )
                }
            }
            ChatMessageMode.OFF -> {
                FarewellTriggerDecision.Ignored("ارسال خداحافظی در تنظیمات خاموش است")
            }
        }
    }

    private fun pruneExpiredLocked(nowMillis: Long, windowMillis: Long) {
        val iterator = senderTimestamps.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMillis - entry.value > windowMillis) {
                iterator.remove()
            }
        }
    }

    private fun resolveSenderKey(senderId: String?, senderName: String): String? {
        val cleanId = senderId?.trim().orEmpty()
        if (cleanId.isNotEmpty()) {
            return "id:${cleanId.lowercase()}"
        }
        val cleanName = normalizeText(senderName)
        if (cleanName.isNotEmpty()) {
            return "name:$cleanName"
        }
        return null
    }
}
