package com.example.domain

/**
 * Time-aware decision produced by [ChatTimePolicy].
 */
sealed class TimeAwareChatAction {
    data class AutoSend(
        val text: String,
        val reason: String
    ) : TimeAwareChatAction()

    data class RequestConfirmation(
        val text: String,
        val reason: String
    ) : TimeAwareChatAction()

    data class Suppressed(
        val reason: String
    ) : TimeAwareChatAction()

    data class DuplicateBlocked(
        val reason: String
    ) : TimeAwareChatAction()
}

/**
 * Stage 3 policy governing greeting (server-time window) and farewell (consensus-driven).
 *
 * Rules:
 * - **Greeting**: evaluated strictly against [ServerClock]. Allowed inside `[start - 3m, end)`
 *   (or `start + 3h` when end is unknown); AUTO in the first 10 minutes, CONFIRM afterward;
 *   never auto-sends if start time or server clock is uncertain; suppressed outside window.
 * - **Farewell**: purely consensus-driven via the Stage 2 distinct-sender counter and sliding
 *   window (no last-30-minutes gate, no unknown-end 45-minute minimum, and no mid-class
 *   time downgrade). When threshold is reached, fires strictly per `settings.mode`
 *   (`AUTO` -> AutoSend, `CONFIRM` -> RequestConfirmation, `OFF` -> Suppressed), even if a
 *   class ends earlier than scheduled or has no known end time.
 * - [ChatMessageMode.OFF] always suppresses both; Stage 1 sent-flags always prevent duplicates.
 */
object ChatTimePolicy {
    /** Matches existing early-join window (3 min before scheduled start). */
    const val GREETING_PRE_START_GRACE_MILLIS: Long = 3 * 60_000L

    /**
     * Evaluates greeting eligibility using [serverClock] and Stage 1 [settings].
     */
    fun evaluateGreeting(
        session: ClassSession,
        settings: GreetingSettings,
        serverClock: ServerClock,
        alreadySent: Boolean = session.greetingSent,
        deviceNowMillis: Long? = null
    ): TimeAwareChatAction {
        if (settings.mode == ChatMessageMode.OFF) {
            return TimeAwareChatAction.Suppressed("ارسال سلام در تنظیمات خاموش است")
        }
        if (alreadySent) {
            return TimeAwareChatAction.DuplicateBlocked("سلام قبلاً برای این جلسه ارسال شده است")
        }

        if (!serverClock.isSynced()) {
            return TimeAwareChatAction.RequestConfirmation(
                text = settings.sanitizedMessageText,
                reason = "ساعت سرور در دسترس نیست؛ برای اطمینان ارسال سلام نیازمند تأیید است"
            )
        }

        val start = session.startTimeMillis
        if (start <= 0L) {
            return TimeAwareChatAction.RequestConfirmation(
                text = settings.sanitizedMessageText,
                reason = "ساعت شروع کلاس نامشخص است؛ ارسال خودکار سلام انجام نمی‌شود"
            )
        }

        val serverNow = if (deviceNowMillis != null) {
            serverClock.adjustedNowMillis(deviceNowMillis)
        } else {
            serverClock.adjustedNowMillis()
        }

        val windowStart = start - GREETING_PRE_START_GRACE_MILLIS
        val windowEnd = if (session.endTimeMillis > start) {
            session.endTimeMillis
        } else {
            start + OngoingSessionPolicy.DEFAULT_UNKNOWN_DURATION_MILLIS
        }

        if (serverNow < windowStart) {
            return TimeAwareChatAction.Suppressed("هنوز زمان مجاز ارسال سلام فرا نرسیده است")
        }
        if (serverNow >= windowEnd) {
            return TimeAwareChatAction.Suppressed("پنجره مجاز ارسال سلام برای این کلاس به پایان رسیده است")
        }

        return when (settings.effectiveMode(startTimeMillis = start, nowMillis = serverNow)) {
            ChatMessageMode.AUTO -> TimeAwareChatAction.AutoSend(
                text = settings.sanitizedMessageText,
                reason = "در بازه مجاز ارسال خودکار سلام (ساعت سرور)"
            )
            ChatMessageMode.CONFIRM -> {
                val reason = if (settings.mode == ChatMessageMode.CONFIRM) {
                    "حالت پیام سلام روی «با تأیید» است؛ پیش از ارسال تأیید شما لازم است."
                } else {
                    val winFa = PersianTextUtils.toPersianDigits(settings.sanitizedAutoWindowMinutes.toString())
                    "پس از پایان $winFa دقیقه اول کلاس؛ ارسال سلام نیازمند تأیید شما است."
                }
                TimeAwareChatAction.RequestConfirmation(
                    text = settings.sanitizedMessageText,
                    reason = reason
                )
            }
            ChatMessageMode.OFF -> TimeAwareChatAction.Suppressed(
                "ارسال سلام در این بازه خاموش است"
            )
        }
    }

    /**
     * Evaluates farewell eligibility solely from Stage 1 [settings], Stage 1 [alreadySent] flag,
     * and Stage 2 [counterDecision] (distinct senders within the configured sliding window).
     *
     * Scheduled class end time, remaining minutes, and mid-class timing NEVER block or downgrade
     * a threshold-reached farewell so early-ending classes are handled accurately.
     */
    fun evaluateFarewell(
        session: ClassSession,
        settings: FarewellSettings,
        serverClock: ServerClock,
        counterDecision: FarewellTriggerDecision,
        alreadySent: Boolean = session.closingSent,
        joinedAtMillis: Long? = null,
        deviceNowMillis: Long? = null
    ): TimeAwareChatAction {
        if (settings.mode == ChatMessageMode.OFF) {
            return TimeAwareChatAction.Suppressed("ارسال خداحافظی در تنظیمات خاموش است")
        }
        if (alreadySent || counterDecision is FarewellTriggerDecision.DuplicateBlocked) {
            return TimeAwareChatAction.DuplicateBlocked("خداحافظی قبلاً برای این جلسه ارسال شده است")
        }

        val hasConsensus = counterDecision is FarewellTriggerDecision.Send ||
            counterDecision is FarewellTriggerDecision.NeedsConfirmation
        if (!hasConsensus) {
            return TimeAwareChatAction.Suppressed("حد نصاب پیام‌های خداحافظی هنوز تکمیل نشده است")
        }

        val consensusReason = when (counterDecision) {
            is FarewellTriggerDecision.Send -> counterDecision.reason
            is FarewellTriggerDecision.NeedsConfirmation -> counterDecision.reason
        }

        return when (settings.mode) {
            ChatMessageMode.AUTO -> TimeAwareChatAction.AutoSend(
                text = settings.sanitizedMessageText,
                reason = consensusReason
            )
            ChatMessageMode.CONFIRM -> TimeAwareChatAction.RequestConfirmation(
                text = settings.sanitizedMessageText,
                reason = "$consensusReason — نیازمند تأیید کاربر"
            )
            ChatMessageMode.OFF -> TimeAwareChatAction.Suppressed("ارسال خداحافظی در تنظیمات خاموش است")
        }
    }
}
