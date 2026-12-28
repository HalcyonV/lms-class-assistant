package com.example.session

import com.example.domain.MessageTriggerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SessionProgressTest {

    @Test
    fun `step labels are clear Persian without vague permanent waiting strings`() {
        assertEquals("در حال ورود...", SessionUiProgress.buildEntryLabel(SessionStepStatus.IN_PROGRESS))
        assertEquals("وارد کلاس شدی", SessionUiProgress.buildEntryLabel(SessionStepStatus.DONE))
        assertEquals("ورود ناموفق", SessionUiProgress.buildEntryLabel(SessionStepStatus.FAILED))

        assertEquals("در حال اتصال صوت...", SessionUiProgress.buildAudioLabel(SessionStepStatus.IN_PROGRESS, enabled = true))
        assertEquals("صوت وصل است (تنها شنونده)", SessionUiProgress.buildAudioLabel(SessionStepStatus.DONE, enabled = true))
        assertEquals("صوت وصل نشد", SessionUiProgress.buildAudioLabel(SessionStepStatus.FAILED, enabled = true))
        assertEquals("صوت دستی", SessionUiProgress.buildAudioLabel(SessionStepStatus.PENDING, enabled = false))

        assertEquals("سلام پس از ورود", SessionUiProgress.buildGreetingLabel(SessionStepStatus.PENDING, enabled = true))
        assertEquals("سلام ارسال شد", SessionUiProgress.buildGreetingLabel(SessionStepStatus.DONE, enabled = true))
        assertEquals("سلام ارسال نشد", SessionUiProgress.buildGreetingLabel(SessionStepStatus.FAILED, enabled = true))
        assertEquals("سلام خودکار خاموش", SessionUiProgress.buildGreetingLabel(SessionStepStatus.PENDING, enabled = false))

        // Ensure old vague strings are completely gone
        val allLabels = listOf(
            SessionUiProgress.buildEntryLabel(SessionStepStatus.PENDING),
            SessionUiProgress.buildEntryLabel(SessionStepStatus.IN_PROGRESS),
            SessionUiProgress.buildAudioLabel(SessionStepStatus.PENDING, true),
            SessionUiProgress.buildAudioLabel(SessionStepStatus.IN_PROGRESS, true),
            SessionUiProgress.buildGreetingLabel(SessionStepStatus.PENDING, true)
        )
        allLabels.forEach { label ->
            assertFalse(label.contains("در انتظار پیوستن به صوت"))
            assertFalse(label.contains("سلام: انتظار"))
            assertFalse(label.contains("خسته نباشید: پایش"))
        }
    }

    @Test
    fun `parses BBB room inspection JSON accurately for connected mobile room and error states`() {
        val rawConnected = """
            {"inMeeting":true,"hasSlides":true,"hasUsersList":true,"audioState":"connected_listen_only","chatInputVisible":false,"chatToggleAvailable":true,"usersToggleAvailable":true,"bodyTextLen":320,"hasErrorText":false,"errorSnippet":""}
        """.trimIndent()
        val connected = BbbRoomInspection.fromJson(rawConnected)
        assertTrue(connected.inMeeting)
        assertTrue(connected.hasSlides)
        assertTrue(connected.hasUsersList)
        assertEquals("connected_listen_only", connected.audioState)
        assertFalse(connected.chatInputVisible)
        assertTrue(connected.chatToggleAvailable)
        assertTrue(connected.usersToggleAvailable)
        assertFalse(connected.hasErrorText)

        val fallback = BbbRoomInspection.fromJson("not-json")
        assertFalse(fallback.inMeeting)
        assertEquals("unknown", fallback.audioState)
    }

    @Test
    fun `automation scripts enforce mic cam echo lockdown safely without mutating MediaDevices and open mobile chat side panel`() {
        // 1. Audio watchdog forbids mic/cam/echo/screen and checks already_connected without refreshing
        val audioJs = BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS
        assertTrue(audioJs.contains("already_connected"))
        assertTrue(audioJs.contains("تنها شنونده"))
        assertTrue(audioJs.contains("پیوستن به صوت جلسه"))
        assertTrue(audioJs.contains("forbidden"))
        assertFalse(audioJs.contains("location.reload"))

        // 2. Mobile chat panel opener targets Public Chat and Users drawer while blocking forbidden controls
        val openPanelJs = BbbAutomationScripts.OPEN_CHAT_PANEL_JS
        assertTrue(openPanelJs.contains("already_open"))
        assertTrue(openPanelJs.contains("clicked_public_chat"))
        assertTrue(openPanelJs.contains("clicked_users_drawer"))
        assertTrue(openPanelJs.contains("userListToggleButton"))
        assertTrue(openPanelJs.contains("چت عمومی"))
        assertTrue(openPanelJs.contains("forbidden"))

        // 3. No JS helper mutates navigator.mediaDevices or sets read-only getUserMedia (breaks BBB webrtc-adapter!)
        val allJs = listOf(
            BbbAutomationScripts.INSPECT_BBB_ROOM_JS,
            BbbAutomationScripts.DISMISS_SESSION_DETAILS_MODAL_JS,
            BbbAutomationScripts.IS_SESSION_DETAILS_MODAL_OPEN_JS,
            BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS,
            BbbAutomationScripts.OPEN_CHAT_PANEL_JS,
            BbbAutomationScripts.CHECK_CHAT_READY_JS,
            BbbAutomationScripts.INSTALL_CHAT_OBSERVER_JS,
            BbbAutomationScripts.READ_PAGE_TEXT_JS
        )
        allJs.forEach { script ->
            assertFalse(script.contains("defineProperty(navigator.mediaDevices"))
            assertFalse(script.contains("writable: false"))
            assertFalse(script.contains("navigator.mediaDevices.getUserMedia ="))
        }

        // 4. Send and verify chat scripts quote greeting safely and detect disabled/hidden/verified states (no generic panel_closed)
        val exactGreeting = MessageTriggerEngine.GREETING_MESSAGE
        assertEquals("سلام استاد وقتتون بخیر", exactGreeting)
        val sendJs = BbbAutomationScripts.buildSendChatMessageJs(exactGreeting)
        assertTrue(sendJs.contains("chat_input_disabled"))
        assertTrue(sendJs.contains("chat_input_hidden"))
        assertFalse(sendJs.contains("panel_closed"))
        assertTrue(sendJs.contains("clicked_send"))
        assertTrue(sendJs.contains(exactGreeting))

        val verifyJs = BbbAutomationScripts.buildVerifyChatMessageSentJs(exactGreeting)
        assertTrue(verifyJs.contains("verified_in_list"))
        assertTrue(verifyJs.contains("verified_cleared"))
    }

    @Test
    fun `desktop chrome user agent and listen-only permission filter block mic and camera`() {
        val ua = BbbWebViewConfig.DESKTOP_CHROME_USER_AGENT
        assertTrue(ua.contains("Windows NT 10.0; Win64; x64"))
        assertTrue(ua.contains("Chrome/134.0.0.0"))
        assertTrue(ua.contains("Safari/537.36"))
        assertFalse(ua.contains("; wv"))
        assertFalse(ua.contains("Version/4.0"))
        assertFalse(ua.contains("Mobile"))

        // Only safe non-capture playback resource passes; audio/video capture and unknown are stripped
        val filtered = BbbWebViewConfig.filterListenOnlySafeResources(
            arrayOf(
                android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE,
                android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE,
                android.webkit.PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID,
                "android.webkit.resource.UNKNOWN_CAPTURE"
            )
        )
        assertEquals(1, filtered.size)
        assertEquals(android.webkit.PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID, filtered[0])

        val micAndCamOnly = BbbWebViewConfig.filterListenOnlySafeResources(
            arrayOf(
                android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE,
                android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE
            )
        )
        assertTrue(micAndCamOnly.isEmpty())

        // Room inspector detects "browser not supported" and excludes error pages from inMeeting
        val inspectJs = BbbAutomationScripts.INSPECT_BBB_ROOM_JS
        assertTrue(inspectJs.contains("browser not supported"))
        assertTrue(inspectJs.contains("update your browser"))
        assertTrue(inspectJs.contains("مرورگر پشتیبانی"))
        assertTrue(inspectJs.contains("session token"))
        assertTrue(inspectJs.contains("var inMeeting = !isWaitingForClass && !hasErrorText &&"))

        // Dynamic Chrome UA preserves newer versions (>= 134) and floors older WebViews (e.g. 124) to Chrome 134
        val matched136 = BbbWebViewConfig.buildDesktopChromeUserAgent(
            "Mozilla/5.0 (Linux; Android 15; Pixel 9; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/136.0.7103.125 Mobile Safari/537.36"
        )
        assertTrue(matched136.contains("Chrome/136.0.0.0"))
        assertFalse(matched136.contains("; wv"))
        assertFalse(matched136.contains("Mobile"))
        assertFalse(matched136.contains("Version/4.0"))

        val flooredFrom124 = BbbWebViewConfig.buildDesktopChromeUserAgent(
            "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/124.0.6367.82 Mobile Safari/537.36"
        )
        assertTrue(flooredFrom124.contains("Chrome/134.0.0.0"))
        assertFalse(flooredFrom124.contains("Chrome/124"))

        // Sensitive sessionToken is redacted from logs and error UI
        assertEquals(
            "https://vc154.ui.ac.ir/html5client/?sessionToken=***",
            BbbWebViewConfig.redactSensitiveUrl("https://vc154.ui.ac.ir/html5client/?sessionToken=abc123SECRET")
        )

        // Extended room inspection fields parse cleanly
        val diagInspection = BbbRoomInspection.fromJson(
            """{"inMeeting":false,"readyState":"complete","childCount":2,"hasAppRoot":true,"hasBbbLoading":true,"pageTitle":"BigBlueButton","visibleSnippet":"Loading..."}"""
        )
        assertEquals("complete", diagInspection.readyState)
        assertEquals(2, diagInspection.childCount)
        assertTrue(diagInspection.hasAppRoot)
        assertTrue(diagInspection.hasBbbLoading)
        assertEquals("BigBlueButton", diagInspection.pageTitle)
        assertEquals("Loading...", diagInspection.visibleSnippet)
        assertFalse(diagInspection.isWaitingForClass)
    }

    @Test
    fun `waiting room detection and session details modal dismissal are safe and accurate`() {
        // 1. Waiting room flag parses from JSON and formats start time clearly
        val waitingInspection = BbbRoomInspection.fromJson(
            """{"inMeeting":false,"hasErrorText":false,"isWaitingForClass":true,"visibleSnippet":"هنوز بیش از یک ساعت تا شروع برگزاری باقی مانده است"}"""
        )
        assertTrue(waitingInspection.isWaitingForClass)
        assertFalse(waitingInspection.inMeeting)
        assertFalse(waitingInspection.hasErrorText)

        assertEquals("منتظر شروع کلاس", SessionUiProgress.buildWaitingEntryLabel(0L))
        val labeled = SessionUiProgress.buildWaitingEntryLabel(1_766_707_200_000L)
        assertTrue(labeled.startsWith("منتظر شروع کلاس (ساعت "))
        assertTrue(labeled.endsWith(")"))

        // 2. Room inspector detects real LMS waiting page text and excludes it from errors and inMeeting
        val inspectJs = BbbAutomationScripts.INSPECT_BBB_ROOM_JS
        assertTrue(inspectJs.contains("تا شروع برگزاری باقی مانده"))
        assertTrue(inspectJs.contains("در شروع زمان برگزاری وارد جلسه شوید"))
        assertTrue(inspectJs.contains("var hasErrorText = !isWaitingForClass &&"))
        assertTrue(inspectJs.contains("var inMeeting = !isWaitingForClass && !hasErrorText &&"))
        assertTrue(inspectJs.contains("isWaitingForClass: isWaitingForClass"))

        // 3. Session Details dismissal script scopes [data-test="closeModal"] strictly inside
        //    [data-test="sessionDetailsModal"] with exact aria-label «بستن جزئیات جلسه»,
        //    and excludes audioModal / protected dialogs with no generic close fallbacks.
        val dismissJs = BbbAutomationScripts.DISMISS_SESSION_DETAILS_MODAL_JS
        assertTrue(dismissJs.contains("""[data-test="sessionDetailsModal"]"""))
        assertTrue(dismissJs.contains("""button[data-test="closeModal"]"""))
        assertTrue(dismissJs.contains("""button[aria-label="بستن جزئیات جلسه"]"""))
        assertTrue(dismissJs.contains("isInsideAudioModal("))
        assertTrue(dismissJs.contains("""closest('[role="dialog"]')"""))
        assertTrue(dismissJs.contains("clicked"))
        assertTrue(dismissJs.contains("audiomodal"))
        assertTrue(dismissJs.contains("message-input"))
        assertTrue(dismissJs.contains("userListContent"))
        assertTrue(dismissJs.contains("normText(sBtn.getAttribute('aria-label') || '') !== targetLabel"))
        assertFalse(dismissJs.contains("modalDismissButton"))
        assertFalse(dismissJs.contains("aria-label*=\"بستن\""))
        assertFalse(dismissJs.contains("aria-label*=\"Close\""))
        assertFalse(dismissJs.contains("متوجه شدم"))
        assertFalse(dismissJs.contains("location.reload"))

        val verifyClosedJs = BbbAutomationScripts.IS_SESSION_DETAILS_MODAL_OPEN_JS
        assertTrue(verifyClosedJs.contains("""button[aria-label="بستن جزئیات جلسه"]"""))
        assertTrue(verifyClosedJs.contains("open"))
        assertTrue(verifyClosedJs.contains("closed"))

        // 4. ClassSession defaults autoJoinEnabled to true and allows opting out per class
        val defaultSession = com.example.domain.ClassSession(
            id = "s1",
            title = "اندیشه اسلامی",
            startTimeMillis = 1000L,
            endTimeMillis = 2000L,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/0123456789ABCDEF0123456789ABCDEF"
        )
        assertTrue(defaultSession.autoJoinEnabled)
        assertFalse(defaultSession.copy(autoJoinEnabled = false).autoJoinEnabled)
    }
}
