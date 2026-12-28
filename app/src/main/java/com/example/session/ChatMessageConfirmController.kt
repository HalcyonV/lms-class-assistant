package com.example.session

enum class ConfirmMessageKind(val labelFa: String) {
    GREETING("سلام"),
    FAREWELL("خداحافظی")
}

data class PendingChatConfirmation(
    val kind: ConfirmMessageKind,
    val eventKey: String,
    val text: String,
    val reason: String,
    val durationSeconds: Int,
    val remainingSeconds: Int
) {
    val progressFraction: Float
        get() = if (durationSeconds <= 0) 0f else (remainingSeconds.toFloat() / durationSeconds.toFloat()).coerceIn(0f, 1f)
}

sealed class ChatConfirmationAction {
    data object Ignore : ChatConfirmationAction()
    data class Show(val pending: PendingChatConfirmation) : ChatConfirmationAction()
    data class Queued(val pending: PendingChatConfirmation) : ChatConfirmationAction()
    data class SendOnce(
        val kind: ConfirmMessageKind,
        val eventKey: String,
        val text: String
    ) : ChatConfirmationAction()

    data class Dismissed(
        val kind: ConfirmMessageKind,
        val eventKey: String,
        val expired: Boolean
    ) : ChatConfirmationAction()
}

/**
 * Pure state machine governing the slim in-session quick confirmation bar for
 * greeting (after 10 min) and farewell (consensus reached in CONFIRM mode).
 *
 * Guarantees:
 * - Send dispatches at most once per event/kind (double-tap safe).
 * - Cancel dismisses without sending and suppresses repeated re-triggers for the same event.
 * - Safe timer expiry: reaching 0 seconds dismisses WITHOUT auto-sending and suppresses
 *   repeated re-triggers for the same event.
 * - Non-overlapping FIFO queue: if a confirmation of another kind (e.g. farewell while greeting
 *   is open) is requested, it is queued instead of dropped or overlapped, and automatically
 *   promoted once the active bar resolves.
 * - Session closure clears both active and queued confirmations immediately.
 */
class ChatMessageConfirmController(
    val defaultCountdownSeconds: Int = DEFAULT_COUNTDOWN_SECONDS
) {
    private val lock = Any()
    private val dismissedEventKeys = HashSet<String>()
    private val sentEventKeys = HashSet<String>()
    private val sentKinds = HashSet<ConfirmMessageKind>()
    private val queue = ArrayDeque<PendingChatConfirmation>()

    var pending: PendingChatConfirmation? = null
        private set

    fun hasQueued(): Boolean = synchronized(lock) { queue.isNotEmpty() }

    fun queuedItems(): List<PendingChatConfirmation> = synchronized(lock) { queue.toList() }

    fun request(
        kind: ConfirmMessageKind,
        eventKey: String,
        rawText: String,
        reason: String,
        alreadySent: Boolean,
        sessionClosed: Boolean,
        countdownSeconds: Int = defaultCountdownSeconds
    ): ChatConfirmationAction = synchronized(lock) {
        if (sessionClosed) {
            pending = null
            queue.clear()
            return ChatConfirmationAction.Ignore
        }
        val cleanText = rawText.trim()
        val cleanKey = eventKey.trim().ifEmpty { "${kind.name.lowercase()}_default" }
        if (alreadySent || cleanText.isEmpty()) {
            return ChatConfirmationAction.Ignore
        }
        if (kind in sentKinds || cleanKey in sentEventKeys || cleanKey in dismissedEventKeys) {
            return ChatConfirmationAction.Ignore
        }
        val current = pending
        if (current != null && (current.eventKey == cleanKey || current.kind == kind)) {
            return ChatConfirmationAction.Ignore
        }
        if (queue.any { it.eventKey == cleanKey || it.kind == kind }) {
            return ChatConfirmationAction.Ignore
        }
        val duration = countdownSeconds.coerceIn(MIN_COUNTDOWN_SECONDS, MAX_COUNTDOWN_SECONDS)
        val item = PendingChatConfirmation(
            kind = kind,
            eventKey = cleanKey,
            text = cleanText,
            reason = reason,
            durationSeconds = duration,
            remainingSeconds = duration
        )
        if (current != null) {
            queue.addLast(item)
            return ChatConfirmationAction.Queued(item)
        }
        pending = item
        return ChatConfirmationAction.Show(item)
    }

    /**
     * Advances the countdown timer by 1 second.
     * Safe expiry behavior: at 0 seconds, dismisses WITHOUT sending, records the event key
     * so the prompt does not repeatedly re-trigger, and promotes any queued confirmation.
     */
    fun tickOneSecond(sessionClosed: Boolean): ChatConfirmationAction = synchronized(lock) {
        val current = pending ?: return ChatConfirmationAction.Ignore
        if (sessionClosed) {
            pending = null
            queue.clear()
            return ChatConfirmationAction.Ignore
        }
        val nextRemaining = (current.remainingSeconds - 1).coerceAtLeast(0)
        if (nextRemaining == 0) {
            dismissedEventKeys.add(current.eventKey)
            pending = null
            promoteNextLocked()
            return ChatConfirmationAction.Dismissed(
                kind = current.kind,
                eventKey = current.eventKey,
                expired = true
            )
        }
        val updated = current.copy(remainingSeconds = nextRemaining)
        pending = updated
        return ChatConfirmationAction.Show(updated)
    }

    fun onSend(sessionClosed: Boolean): ChatConfirmationAction = synchronized(lock) {
        val current = pending ?: return ChatConfirmationAction.Ignore
        pending = null
        if (sessionClosed) {
            queue.clear()
            return ChatConfirmationAction.Ignore
        }
        if (current.kind in sentKinds || current.eventKey in sentEventKeys) {
            promoteNextLocked()
            return ChatConfirmationAction.Ignore
        }
        sentKinds.add(current.kind)
        sentEventKeys.add(current.eventKey)
        pruneInvalidQueuedLocked()
        promoteNextLocked()
        return ChatConfirmationAction.SendOnce(
            kind = current.kind,
            eventKey = current.eventKey,
            text = current.text
        )
    }

    fun onCancel(): ChatConfirmationAction = synchronized(lock) {
        val current = pending ?: return ChatConfirmationAction.Ignore
        pending = null
        dismissedEventKeys.add(current.eventKey)
        pruneInvalidQueuedLocked()
        promoteNextLocked()
        return ChatConfirmationAction.Dismissed(
            kind = current.kind,
            eventKey = current.eventKey,
            expired = false
        )
    }

    fun markAlreadySent(kind: ConfirmMessageKind, eventKey: String? = null) = synchronized(lock) {
        sentKinds.add(kind)
        if (!eventKey.isNullOrBlank()) {
            sentEventKeys.add(eventKey.trim())
        }
        pruneInvalidQueuedLocked()
        if (pending?.kind == kind) {
            pending = null
            promoteNextLocked()
        }
    }

    fun isDismissed(eventKey: String): Boolean = synchronized(lock) {
        eventKey.trim() in dismissedEventKeys
    }

    fun onSessionClosed() = synchronized(lock) {
        pending = null
        queue.clear()
    }

    fun reset(greetingAlreadySent: Boolean = false, farewellAlreadySent: Boolean = false) = synchronized(lock) {
        pending = null
        queue.clear()
        dismissedEventKeys.clear()
        sentEventKeys.clear()
        sentKinds.clear()
        if (greetingAlreadySent) sentKinds.add(ConfirmMessageKind.GREETING)
        if (farewellAlreadySent) sentKinds.add(ConfirmMessageKind.FAREWELL)
    }

    private fun pruneInvalidQueuedLocked() {
        val iterator = queue.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            if (item.kind in sentKinds || item.eventKey in sentEventKeys || item.eventKey in dismissedEventKeys) {
                iterator.remove()
            }
        }
    }

    private fun promoteNextLocked() {
        if (pending != null) return
        pruneInvalidQueuedLocked()
        if (queue.isNotEmpty()) {
            pending = queue.removeFirst()
        }
    }

    companion object {
        const val DEFAULT_COUNTDOWN_SECONDS = 20
        const val MIN_COUNTDOWN_SECONDS = 3
        const val MAX_COUNTDOWN_SECONDS = 120
    }
}
