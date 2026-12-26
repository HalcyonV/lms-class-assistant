package com.example.session

data class PendingQuickComment(
    val chipIndex: Int,
    val text: String
)

sealed class QuickCommentAction {
    data object Ignore : QuickCommentAction()
    data class ShowConfirm(val pending: PendingQuickComment) : QuickCommentAction()
    data class SendNow(val chipIndex: Int, val text: String) : QuickCommentAction()
}

/**
 * Pure state machine guarding manual quick-comment taps behind an optional confirmation dialog.
 * Guarantees:
 * - Cancel sends nothing.
 * - Confirm dispatches at most once (double-taps are ignored).
 * - Closing the session clears any pending confirmation so stale dialogs never survive class end.
 * - When confirmation is disabled in Settings, taps return [QuickCommentAction.SendNow] directly.
 * - Automatic greeting/closing messages never pass through this controller.
 */
class QuickCommentConfirmController {
    var pending: PendingQuickComment? = null
        private set

    fun onChipClicked(
        chipIndex: Int,
        rawText: String,
        confirmEnabled: Boolean,
        sessionClosed: Boolean
    ): QuickCommentAction {
        if (sessionClosed) {
            pending = null
            return QuickCommentAction.Ignore
        }
        val clean = rawText.trim()
        if (clean.isEmpty()) return QuickCommentAction.Ignore

        if (!confirmEnabled) {
            pending = null
            return QuickCommentAction.SendNow(chipIndex, clean)
        }

        if (pending != null) {
            return QuickCommentAction.Ignore
        }

        val item = PendingQuickComment(chipIndex = chipIndex, text = clean)
        pending = item
        return QuickCommentAction.ShowConfirm(item)
    }

    fun onConfirm(sessionClosed: Boolean): QuickCommentAction {
        val current = pending ?: return QuickCommentAction.Ignore
        pending = null
        if (sessionClosed) return QuickCommentAction.Ignore
        return QuickCommentAction.SendNow(current.chipIndex, current.text)
    }

    fun onCancel() {
        pending = null
    }

    fun onSessionClosed() {
        pending = null
    }
}
