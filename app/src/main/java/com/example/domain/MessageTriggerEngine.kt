package com.example.domain

/**
 * Pure-Kotlin state machine governing exact greeting/closing chat messages
 * and guaranteeing zero duplicate dispatches per class session.
 */
@Deprecated("Use ChatTimePolicy and FarewellChatCounter instead")
class MessageTriggerEngine(
    val classId: String,
    val endTimeMillis: Long,
    initialGreetingSent: Boolean = false,
    initialClosingSent: Boolean = false
) {
    companion object {
        const val GREETING_MESSAGE = "سلام استاد وقتتون بخیر"
        const val CLOSING_MESSAGE = "خسته نباشید استاد"
        private const val TRIGGER_PHRASE = "خسته نباشید"
        private val NORMALIZED_TRIGGER = PersianTextUtils.normalizePersianForMatch(TRIGGER_PHRASE)
    }

    @Volatile
    private var greetingSent: Boolean = initialGreetingSent

    @Volatile
    private var closingSent: Boolean = initialClosingSent

    @Volatile
    private var sessionClosed: Boolean = false

    private val seenMessageFingerprints = LinkedHashSet<String>()
    private val lock = Any()

    fun isGreetingSent(): Boolean = greetingSent
    fun isClosingSent(): Boolean = closingSent
    fun isSessionClosed(): Boolean = sessionClosed

    fun markSessionClosed() = synchronized(lock) {
        sessionClosed = true
    }

    /**
     * Decides whether the start-of-class greeting should be dispatched right now.
     */
    fun onSessionConnected(greetingEnabled: Boolean): MessageDecision = synchronized(lock) {
        if (sessionClosed) return MessageDecision.None(reason = "جلسه پایان یافته است؛ پیامی ارسال نمی‌شود")
        if (!greetingEnabled) return MessageDecision.None(reason = "پیام‌های خودکار در تنظیمات غیرفعال است")
        if (greetingSent) return MessageDecision.DuplicateBlocked(GREETING_MESSAGE, "سلام قبلاً برای این کلاس ارسال شده است")
        greetingSent = true
        return MessageDecision.Send(
            kind = MessageKind.GREETING,
            text = GREETING_MESSAGE,
            reason = "شروع کلاس و اتصال موفق (فقط یک‌بار)"
        )
    }

    /**
     * Evaluates an incoming public chat message from the room.
     * Ignores self-authored messages, already-seen messages, and non-matching text.
     */
    fun onChatMessageReceived(
        messageId: String?,
        senderName: String,
        text: String,
        isSelf: Boolean,
        greetingEnabled: Boolean
    ): MessageDecision = synchronized(lock) {
        if (sessionClosed) return MessageDecision.None("جلسه پایان یافته است؛ پیامی ارسال نمی‌شود")
        if (isSelf) return MessageDecision.None("پیام ارسالی خود کاربر نادیده گرفته شد")
        val normalizedText = PersianTextUtils.normalizePersianForMatch(text)
        if (normalizedText.isEmpty()) return MessageDecision.None("پیام خالی نادیده گرفته شد")

        val fingerprint = if (!messageId.isNullOrBlank()) {
            "id:$messageId"
        } else {
            "txt:${PersianTextUtils.normalizePersianForMatch(senderName)}|$normalizedText"
        }
        if (!seenMessageFingerprints.add(fingerprint)) {
            return MessageDecision.None("پیام تکراری چت قبلاً بررسی شده است")
        }

        // Guard against reacting to our own echoed message if isSelf couldn't be determined by DOM
        val normalizedOwnGreeting = PersianTextUtils.normalizePersianForMatch(GREETING_MESSAGE)
        val normalizedOwnClosing = PersianTextUtils.normalizePersianForMatch(CLOSING_MESSAGE)
        if (normalizedText == normalizedOwnGreeting || normalizedText == normalizedOwnClosing) {
            return MessageDecision.None("پیام ارسالی ربات نادیده گرفته شد")
        }

        if (!normalizedText.contains(NORMALIZED_TRIGGER)) {
            return MessageDecision.None("عبارت «$TRIGGER_PHRASE» در پیام یافت نشد")
        }

        if (!greetingEnabled) {
            return MessageDecision.None("پیام‌های خودکار در تنظیمات غیرفعال است")
        }
        if (closingSent) {
            return MessageDecision.DuplicateBlocked(CLOSING_MESSAGE, "«$CLOSING_MESSAGE» قبلاً ارسال شده است")
        }
        closingSent = true
        return MessageDecision.Send(
            kind = MessageKind.CLOSING_BY_CHAT,
            text = CLOSING_MESSAGE,
            reason = "دریافت «$TRIGGER_PHRASE» از شرکت‌کننده دیگر (${senderName.ifBlank { "کاربر" }})"
        )
    }

    /**
     * Evaluates whether the scheduled end time has been reached.
     */
    fun onClockTick(
        nowMillis: Long,
        greetingEnabled: Boolean
    ): MessageDecision = synchronized(lock) {
        if (sessionClosed) return MessageDecision.None("جلسه پایان یافته است؛ پیامی ارسال نمی‌شود")
        if (endTimeMillis <= 0L) {
            return MessageDecision.None("ساعت پایان کلاس در تقویم مشخص نیست؛ منتظر «$TRIGGER_PHRASE» در چت")
        }
        if (nowMillis < endTimeMillis) {
            return MessageDecision.None("هنوز به زمان پایان کلاس نرسیده‌ایم")
        }
        if (!greetingEnabled) {
            return MessageDecision.None("پیام‌های خودکار در تنظیمات غیرفعال است")
        }
        if (closingSent) {
            return MessageDecision.DuplicateBlocked(CLOSING_MESSAGE, "«$CLOSING_MESSAGE» قبلاً ارسال شده است")
        }
        closingSent = true
        return MessageDecision.Send(
            kind = MessageKind.CLOSING_BY_TIME,
            text = CLOSING_MESSAGE,
            reason = "رسیدن به زمان پایان برنامه‌ریزی‌شده کلاس"
        )
    }

    /**
     * Explicit trigger for Safe Test simulation when a sample class has no fabricated end time.
     */
    fun onSimulatedEndReached(greetingEnabled: Boolean): MessageDecision = synchronized(lock) {
        if (sessionClosed) return MessageDecision.None("جلسه پایان یافته است؛ پیامی ارسال نمی‌شود")
        if (!greetingEnabled) {
            return MessageDecision.None("پیام‌های خودکار خاموش است")
        }
        if (closingSent) {
            return MessageDecision.DuplicateBlocked(CLOSING_MESSAGE, "«$CLOSING_MESSAGE» قبلاً ارسال شده است")
        }
        closingSent = true
        return MessageDecision.Send(
            kind = MessageKind.CLOSING_BY_TIME,
            text = CLOSING_MESSAGE,
            reason = "پایان آزمایشی کلاس"
        )
    }

    /**
     * Restores persisted flags if the service or WebView reconnects mid-class.
     */
    fun restoreFlags(greetingAlreadySent: Boolean, closingAlreadySent: Boolean) = synchronized(lock) {
        if (greetingAlreadySent) greetingSent = true
        if (closingAlreadySent) closingSent = true
    }

    /**
     * Rolls back the in-memory flag if a real WebView send action genuinely failed before dispatch.
     */
    fun rollbackUnsent(kind: MessageKind) {
        synchronized(lock) {
            if (sessionClosed) return
            when (kind) {
                MessageKind.GREETING -> greetingSent = false
                MessageKind.CLOSING_BY_CHAT, MessageKind.CLOSING_BY_TIME -> closingSent = false
            }
        }
    }
}

enum class MessageKind {
    GREETING,
    CLOSING_BY_CHAT,
    CLOSING_BY_TIME
}

sealed class MessageDecision {
    data class Send(
        val kind: MessageKind,
        val text: String,
        val reason: String
    ) : MessageDecision()

    data class DuplicateBlocked(
        val text: String,
        val reason: String
    ) : MessageDecision()

    data class None(val reason: String) : MessageDecision()
}
