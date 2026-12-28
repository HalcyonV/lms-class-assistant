package com.example

import com.example.session.BbbAutomationScripts
import com.example.session.SessionStage4Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage14DomAlignmentTest {

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    @Test
    fun `verified real mobile selectors are prioritized across inspection, audio, chat, and slide scripts`() {
        val inspectJs = BbbAutomationScripts.INSPECT_BBB_ROOM_JS
        val audioJs = BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS
        val openChatJs = BbbAutomationScripts.OPEN_CHAT_PANEL_JS
        val fitJs = BbbAutomationScripts.FIT_SLIDE_TO_SCREEN_JS
        val dismissJs = BbbAutomationScripts.DISMISS_SESSION_DETAILS_MODAL_JS
        val isDetailsOpenJs = BbbAutomationScripts.IS_SESSION_DETAILS_MODAL_OPEN_JS

        // toggleUserList prioritized before legacy userListToggleButton/toggleUserListButton
        assertTrue(inspectJs.indexOf("""[data-test="toggleUserList"]""") < inspectJs.indexOf("""[data-test="userListToggleButton"]"""))
        assertTrue(openChatJs.indexOf("""'[data-test="toggleUserList"]'""") < openChatJs.indexOf("""'[data-test="userListToggleButton"]'"""))

        // fitToWidthButton prioritized before legacy fitToWidth
        assertTrue(fitJs.indexOf("""button[data-test="fitToWidthButton"]""") < fitJs.indexOf("""button[data-test="fitToWidth"]"""))
        assertTrue(inspectJs.contains("""[data-test="prevSlide"]"""))
        assertTrue(inspectJs.contains("""[data-test="nextSlide"]"""))
        assertTrue(inspectJs.contains("""[data-test="skipSlide"]"""))
        assertTrue(inspectJs.contains("""[data-test="fitToWidthButton"]"""))

        // joinAudio + «پیوستن به صدا» supported in inspection and audio joiner
        assertTrue(inspectJs.contains("joinaudio"))
        assertTrue(inspectJs.contains("پیوستن به صدا"))
        assertTrue(audioJs.contains("""button[data-test="joinAudio"]"""))
        assertTrue(audioJs.contains("پیوستن به صدا"))

        // sessionDetailsModal supported in inspection, dismissal, open check, and chat modal blocking
        assertTrue(inspectJs.contains("""[data-test="sessionDetailsModal"]"""))
        assertTrue(dismissJs.contains("""[data-test="sessionDetailsModal"]"""))
        assertTrue(isDetailsOpenJs.contains("""[data-test="sessionDetailsModal"]"""))
        assertTrue(openChatJs.contains("""[data-test="sessionDetailsModal"]"""))
    }

    @Test
    fun `both audio modal title variants and audio modal close protection are enforced`() {
        val scripts = listOf(
            BbbAutomationScripts.INSPECT_BBB_ROOM_JS,
            BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS,
            BbbAutomationScripts.OPEN_CHAT_PANEL_JS
        )
        scripts.forEach { js ->
            assertTrue(js.contains("چگونه می‌خواهید صدای خود را متصل کنید"))
            assertTrue(js.contains("نحوهٔ پیوستن به صدا را انتخاب کنید"))
            assertTrue(js.contains("بستن چگونه می‌خواهید صدای خود را متصل کنید"))
            assertTrue(js.contains("isAudioModalEl("))
        }
        assertTrue(BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS.contains("بستن چگونه می‌خواهید صدای خود را متصل کنید"))
    }

    @Test
    fun `listenOnlyBtn is never treated as connected fallback and confirmation persists safely`() {
        val inspectJs = BbbAutomationScripts.INSPECT_BBB_ROOM_JS
        val fallbackStart = inspectJs.indexOf("// Fallback check:")
        assertTrue(fallbackStart >= 0)
        val fallbackCode = inspectJs.substring(fallbackStart, inspectJs.indexOf("var audioState =", fallbackStart))
            .lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")

        assertFalse("listenOnlyBtn must NOT be in connected fallback", fallbackCode.contains("listenOnlyBtn"))
        assertTrue(fallbackCode.contains("""[data-test="leaveAudio"], [data-test="leaveListenOnly"]"""))
        assertTrue(fallbackCode.contains("isInsideAudioModal("))

        assertTrue(inspectJs.contains("window.__uiLmsAudioConnectedConfirmed = true;"))
        assertTrue(inspectJs.contains("window.__uiLmsAudioConnectedConfirmed = false;"))
        assertTrue(inspectJs.contains("if (audioConnecting) audioState = 'connecting';"))
        assertTrue(inspectJs.contains("else if (audioConnectedListenOnly || (!modalOpen && !!window.__uiLmsAudioConnectedConfirmed)) audioState = 'connected_listen_only';"))
        assertTrue(BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS.contains("window.__uiLmsAudioConnectedConfirmed"))
    }

    @Test
    fun `session details dismissal scopes closeModal strictly away from audioModal`() {
        val dismissJs = BbbAutomationScripts.DISMISS_SESSION_DETAILS_MODAL_JS
        val dismissCode = dismissJs.lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
        val detailsIdx = dismissCode.indexOf("""var detailsModals = Array.from(document.querySelectorAll('[data-test="sessionDetailsModal"]'))""")
        val closeModalIdx = dismissCode.indexOf("""button[data-test="closeModal"]""", startIndex = detailsIdx.coerceAtLeast(0))
        assertTrue(detailsIdx >= 0 && closeModalIdx > detailsIdx)
        assertTrue(dismissCode.contains("!isElementVisible(modal) || isInsideAudioModal(modal)"))
        assertTrue(dismissCode.contains("normText(sBtn.getAttribute('aria-label') || '') !== targetLabel"))
        assertTrue(dismissCode.contains("if (!isVisible(btn) || isInsideAudioModal(btn)) continue;"))
    }

    @Test
    fun `forbidden controls block mic, video, raise hand, reactions, leave, logout, and end meeting`() {
        val audioJs = BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS
        val openChatJs = BbbAutomationScripts.OPEN_CHAT_PANEL_JS

        val sharedForbidden = listOf(
            "microphonebtn",
            "میکروفن",
            "joinvideo",
            "هم رسانی دوربین",
            "raisehandbtn",
            "reactionsbutton",
            "leavemeetingdropdown",
            "directlogoutbutton",
            "endmeetingbutton",
            "closemodal"
        )
        sharedForbidden.forEach { token ->
            assertTrue("TRY_JOIN_LISTEN_ONLY_JS must forbid '$token'", audioJs.contains(token))
            assertTrue("OPEN_CHAT_PANEL_JS must forbid '$token'", openChatJs.contains(token))
        }
        assertTrue(audioJs.contains("دست خود را بالا ببرید"))
        assertTrue(audioJs.contains("ترک کردن"))
        assertTrue(audioJs.contains("minimizepresentation"))
        assertTrue(openChatJs.contains("پنهان"))
        assertTrue(openChatJs.contains("'hide'"))
    }

    @Test
    fun `OPEN_CHAT_PANEL_JS checks blocking modal before chat open and rejects non-chat inputs`() {
        val openChatJs = BbbAutomationScripts.OPEN_CHAT_PANEL_JS
        val blockingCheckIdx = openChatJs.indexOf("if (hasBlockingModal())")
        val inputStateIdx = openChatJs.indexOf("var inputState = getPublicChatInputState();")
        assertTrue(blockingCheckIdx >= 0 && inputStateIdx > blockingCheckIdx)

        // All chat input selectors still require chat/message/public-chat metadata, never bare input[aria="حاضر"]
        listOf(
            BbbAutomationScripts.INSPECT_BBB_ROOM_JS,
            BbbAutomationScripts.OPEN_CHAT_PANEL_JS,
            BbbAutomationScripts.CHECK_CHAT_READY_JS,
            BbbAutomationScripts.buildSendChatMessageJs("سلام"),
            BbbAutomationScripts.buildVerifyChatMessageSentJs("سلام")
        ).forEach { script ->
            assertTrue(script.contains("""aria.includes(norm"""))
            assertTrue(script.contains("ورودی پیام برای گپ گپ عمومی"))
            assertTrue(script.contains("پیام گپ عمومی"))
            assertFalse("must never target attendance input 'حاضر'", script.contains("حاضر"))
        }
    }

    @Test
    fun `visibility checks use getComputedStyle and chat send distinguishes disabled vs hidden`() {
        val scripts = listOf(
            BbbAutomationScripts.INSPECT_BBB_ROOM_JS,
            BbbAutomationScripts.DISMISS_SESSION_DETAILS_MODAL_JS,
            BbbAutomationScripts.IS_SESSION_DETAILS_MODAL_OPEN_JS,
            BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS,
            BbbAutomationScripts.OPEN_CHAT_PANEL_JS,
            BbbAutomationScripts.CHECK_CHAT_READY_JS,
            BbbAutomationScripts.FIT_SLIDE_TO_SCREEN_JS,
            BbbAutomationScripts.buildSendChatMessageJs("سلام")
        )
        scripts.forEach { js ->
            assertTrue(js.contains("window.getComputedStyle"))
            assertTrue(js.contains("st.display === 'none'"))
            assertTrue(js.contains("st.visibility === 'hidden'"))
            assertTrue(js.contains("parseFloat(st.opacity || '1') <= 0"))
        }

        val sendJs = BbbAutomationScripts.buildSendChatMessageJs("سلام")
        assertTrue(sendJs.contains("chat_input_disabled"))
        assertTrue(sendJs.contains("chat_input_hidden"))
        assertFalse(sendJs.contains("panel_closed"))
        assertTrue(BbbAutomationScripts.OPEN_CHAT_PANEL_JS.contains("chat_input_disabled"))
        assertTrue(BbbAutomationScripts.CHECK_CHAT_READY_JS.contains("input_disabled"))
    }

    @Test
    fun `FIT_SLIDE_TO_SCREEN_JS uses querySelectorAll, handles chat overlay and fit-to-page state`() {
        val fitJs = BbbAutomationScripts.FIT_SLIDE_TO_SCREEN_JS
        assertTrue(fitJs.contains("document.querySelectorAll(selectors[i])"))
        assertFalse(fitJs.contains("tryClick(document.querySelector("))
        assertTrue(fitJs.contains("chat_covering_slide"))
        assertTrue(fitJs.contains("متناسب با صفحه"))
        assertTrue(fitJs.contains("pointermove"))
        assertTrue(fitJs.contains("mousemove"))
    }

    @Test
    fun `canAttemptGreeting respects in-flight guards while preserving 7-arg signature`() {
        // Legacy 7-argument call still compiles and allows greeting when ready
        assertTrue(
            SessionStage4Rules.canAttemptGreeting(
                alreadySent = false,
                chatSendInFlight = false,
                modalBlocking = false,
                audioReady = true,
                greetingAttempts = 0,
                lastAttemptMillis = 0L,
                nowMillis = 50_000L
            )
        )

        // Blocked when chatPanelOpeningInFlight = true
        assertFalse(
            SessionStage4Rules.canAttemptGreeting(
                alreadySent = false,
                chatSendInFlight = false,
                modalBlocking = false,
                audioReady = true,
                greetingAttempts = 0,
                lastAttemptMillis = 0L,
                nowMillis = 50_000L,
                chatPanelOpeningInFlight = true
            )
        )

        // Blocked when sessionDetailsDismissInFlight = true
        assertFalse(
            SessionStage4Rules.canAttemptGreeting(
                alreadySent = false,
                chatSendInFlight = false,
                modalBlocking = false,
                audioReady = true,
                greetingAttempts = 0,
                lastAttemptMillis = 0L,
                nowMillis = 50_000L,
                sessionDetailsDismissInFlight = true
            )
        )
    }

    @Test
    fun `transient chat failures do not consume greetingAttempts and SessionActivity wires v1_4 fixes`() {
        val transients = listOf("opening_in_flight", "modal_blocking", "chat_input_disabled", "input_disabled")
        transients.forEach { code ->
            assertTrue("Expected transient: $code", SessionStage4Rules.isTransientChatFailure(code))
        }
        assertFalse(SessionStage4Rules.isTransientChatFailure("chat_not_found"))
        assertFalse(SessionStage4Rules.isTransientChatFailure("unverified"))
        assertFalse(SessionStage4Rules.isTransientChatFailure("js_empty_or_timeout"))
        assertEquals(
            setOf("opening_in_flight", "modal_blocking", "chat_input_disabled", "input_disabled"),
            SessionStage4Rules.TRANSIENT_CHAT_FAILURES
        )

        val src = resolveProjectFile("app/src/main/java/com/example/session/SessionActivity.kt").readText()
        assertTrue(src.contains("val wasInMeeting = detectedBbbDom"))
        assertTrue(src.contains("if (!wasInMeeting)"))
        assertTrue(src.contains("ensureMobileChatPanelOpenDetailed("))
        assertTrue(src.contains("greetingAttempts = (greetingAttempts - 1).coerceAtLeast(0)"))
        assertTrue(src.contains("target.zoomOut()"))
        assertTrue(src.contains("برای تنظیم اسلاید ابتدا پنل گپ را ببندید."))
        assertTrue(src.contains("if (userTriggered && result == \"not_found\")"))
        assertTrue(src.contains("js_empty_or_timeout"))
        assertTrue(src.contains("drawer_already_open"))
        assertTrue(src.contains("chat_not_found"))
        assertTrue(src.contains("chat_waiting"))
    }

    @Test
    fun `buildConfig version matches 1_4 and versionCode 18`() {
        assertEquals("1.4", BuildConfig.VERSION_NAME)
        assertEquals(18, BuildConfig.VERSION_CODE)
    }
}
