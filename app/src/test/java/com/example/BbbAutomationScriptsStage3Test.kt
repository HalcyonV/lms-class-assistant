package com.example

import com.example.session.BbbAutomationScripts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BbbAutomationScriptsStage3Test {

    @Test
    fun `INSPECT_BBB_ROOM_JS normalizes Arabic variants strips NBSP and Bidi and excludes chat containers`() {
        val js = BbbAutomationScripts.INSPECT_BBB_ROOM_JS

        // Arabic/Urdu variants normalized to Persian
        assertTrue(js.contains(".replace(/[يىے]/g, 'ی')"))
        assertTrue(js.contains(".replace(/ك/g, 'ک')"))
        assertTrue(js.contains(".replace(/ة/g, 'ه')"))

        // NBSP, Bidi controls, BOM, ZWNJ handling
        assertTrue(js.contains("\\u00a0"))
        assertTrue(js.contains("\\u061c"))
        assertTrue(js.contains("\\u200e"))
        assertTrue(js.contains("\\u200f"))
        assertTrue(js.contains("\\u202a-\\u202e"))
        assertTrue(js.contains("\\u2066-\\u2069"))
        assertTrue(js.contains("\\ufeff"))
        assertTrue(js.contains("\\u200c"))

        // Chat containers excluded from waiting, meeting-ended, and error checks without mutating live DOM
        assertTrue(js.contains("clone.querySelectorAll('[data-test=\"chatMessages\"], [data-test=\"publicChat\"]"))
        assertTrue(js.contains("var nonChatNorm = norm(nonChatText);"))
        assertFalse(js.contains("bodyNorm.includes("))

        // Existing safety/contract markers preserved
        assertTrue(js.contains("var isWaitingForClass ="))
        assertTrue(js.contains("var hasMeetingEndedText = !isWaitingForClass &&"))
        assertTrue(js.contains("var hasErrorText = !isWaitingForClass &&"))
        assertTrue(js.contains("var inMeeting = !isWaitingForClass && !hasErrorText &&"))

        // All 14 required waiting phrases
        val requiredWaitingPhrases = listOf(
            "هنوز جلسه فعال نشده",
            "جلسه هنوز فعال نشده",
            "تخمین زمان انتظار",
            "در انتظار شروع",
            "در انتظار فعال شدن",
            "در انتظار ورود استاد",
            "منتظر فعال شدن",
            "منتظر ورود استاد",
            "منتظر تایید",
            "هنوز باز نشده",
            "waiting for moderator",
            "waiting for a moderator",
            "guest lobby",
            "session is not active"
        )
        requiredWaitingPhrases.forEach { phrase ->
            assertTrue("Missing waiting phrase: $phrase", js.contains("nonChatNorm.includes('$phrase')"))
        }
    }

    @Test
    fun `buildInstallChatObserverJs enforces single-level public-only observer with WeakSet stable fingerprint isPreJoin debounce and V2 fallback`() {
        val js = BbbAutomationScripts.buildInstallChatObserverJs("علی رضایی")

        // Backwards-compatible alias matches default builder
        assertEquals(BbbAutomationScripts.buildInstallChatObserverJs(""), BbbAutomationScripts.INSTALL_CHAT_OBSERVER_JS)

        // Single-level selection, no nested double-reporting
        assertTrue(js.contains("container.querySelectorAll('[data-test=\"msgListItem\"], [data-test=\"chatMessage\"]')"))
        assertTrue(js.contains("if (node.querySelector('[data-test=\"msgListItem\"], [data-test=\"chatMessage\"]')) continue;"))

        // Separate text, sender, and timestamp extraction
        assertTrue(js.contains("function extractMessageText(node)"))
        assertTrue(js.contains("function extractSenderRaw(node)"))
        assertTrue(js.contains("function extractTimestamp(node)"))

        // Public chat only (excludes private chats) and ignores system/welcome messages
        assertTrue(js.contains("function isPrivateChatContainer(el)"))
        assertTrue(js.contains("privateChat"))
        assertTrue(js.contains("چت خصوصی"))
        assertTrue(js.contains("function isSystemMessageRow(node)"))
        assertTrue(js.contains("chatwelcomemessage"))

        // No fake default participant name and no DOM index in fingerprint
        assertFalse(js.contains("شرکت‌کننده"))
        assertFalse(Regex("""\bidx\b""").containsMatchIn(js))
        assertTrue(js.contains("var processedNodes = new WeakSet();"))
        assertTrue(js.contains("function computeStableFingerprint("))

        // Group messages reuse lastSender and reset on container remount
        assertTrue(js.contains("var lastSender = '';"))
        assertTrue(js.contains("else if (lastSender)"))

        // Initial scan and container remount mark isPreJoin=true; live updates mark false
        assertTrue(js.contains("scanContainer(currentContainer, true);"))
        assertTrue(js.contains("scheduleContainerScan(false);"))
        assertTrue(js.contains("isPreJoin: !!isPreJoin"))

        // no_body guard resets installed flag to false
        val noBodyIdx = js.indexOf("if (!document.body)")
        assertTrue(noBodyIdx >= 0)
        val noBodyBlock = js.substring(noBodyIdx, (noBodyIdx + 160).coerceAtMost(js.length))
        assertTrue(noBodyBlock.contains("window.__uiLmsChatObserverInstalled = false;"))
        assertTrue(noBodyBlock.contains("return 'no_body';"))

        // 200ms debounce and container-scoped MutationObserver
        assertTrue(js.contains("var DEBOUNCE_MS = 200;"))
        assertTrue(js.contains("containerObserver.observe(currentContainer, { childList: true, subtree: true });"))
        assertTrue(js.contains("containerObserver.disconnect();"))

        // Consistent-or-null senderId, isSelf, isInstructor
        assertTrue(js.contains("function resolveSenderId("))
        assertTrue(js.contains("return null;"))
        assertTrue(js.contains("userListItemCurrent"))
        assertTrue(js.contains("__uiLmsModeratorCache"))
        assertTrue(js.contains("isSelf: isSelf"))
        assertTrue(js.contains("isInstructor: isInstructor"))

        // Bridge emission V2 with fallback to legacy onChatMessage
        assertTrue(js.contains("bridge.onChatMessageV2"))
        assertTrue(js.contains("bridge.onChatMessage(payloadObj.id, payloadObj.sender, payloadObj.text)"))
    }

    @Test
    fun `buildInstallChatObserverJs safely quotes currentUserName against JS injection`() {
        val hostile = "\"; alert('xss'); //\n</script>\\"
        val js = BbbAutomationScripts.buildInstallChatObserverJs(hostile)
        val expectedQuoted = org.json.JSONObject.quote(hostile.trim())
        val assignedLine = js.lineSequence().first { it.trimStart().startsWith("var configuredCurrentUser = ") }.trim()

        assertEquals("var configuredCurrentUser = $expectedQuoted;", assignedLine)
        assertFalse(assignedLine.contains("\n"))
        assertTrue(assignedLine.contains("\\n"))
        assertTrue(assignedLine.contains("\\\""))
        assertTrue(assignedLine.contains("\\\\"))
        assertFalse(js.contains("var configuredCurrentUser = \"\"; alert('xss')"))
    }

    @Test
    fun `OPEN_CHAT_PANEL_JS removes chatTitle dispatches resize scrolls chat and refreshes role caches`() {
        val js = BbbAutomationScripts.OPEN_CHAT_PANEL_JS

        assertFalse(js.contains("chatTitle"))
        assertTrue(js.contains("new Event('resize')"))
        assertTrue(js.contains("scrollTop = containers[c].scrollHeight"))
        assertTrue(js.contains("refreshUserCache()"))
        assertTrue(js.contains("__uiLmsModeratorCache"))
        assertTrue(js.contains("__uiLmsCurrentUserName"))
        assertTrue(js.contains("forbidden"))
        assertTrue(js.contains("already_open"))
        assertTrue(js.contains("clicked_public_chat"))
        assertTrue(js.contains("clicked_users_drawer"))
    }

    @Test
    fun `FIT_SLIDE_TO_SCREEN_JS scrolls to top dispatches resize clicks inactive fitToWidth and never mentions mic camera or audio`() {
        val js = BbbAutomationScripts.FIT_SLIDE_TO_SCREEN_JS

        assertTrue(js.contains("window.scrollTo(0, 0);"))
        assertTrue(js.contains("new Event('resize')"))
        assertTrue(js.contains("fitToWidth"))
        assertTrue(js.contains("aria-pressed"))
        assertTrue(js.contains("already_active"))
        assertTrue(js.contains("clicked_fit_to_width"))

        val lower = js.lowercase()
        val forbiddenMentions = listOf(
            "microphone", "mic", "میکروفون",
            "camera", "webcam", "وبکم", "دوربین",
            "audio", "صوت",
            "echo", "اکو",
            "screenshare", "share screen",
            "mediadevices", "getusermedia"
        )
        forbiddenMentions.forEach { term ->
            assertFalse("FIT_SLIDE_TO_SCREEN_JS must not reference '$term'", lower.contains(term))
        }
    }
}
