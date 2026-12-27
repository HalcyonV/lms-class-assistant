package com.example

import com.example.domain.LateGreetingDecision
import com.example.domain.LateJoinGreetingController
import com.example.domain.LmsUrlPolicy
import com.example.domain.MessageDecision
import com.example.domain.MessageKind
import com.example.domain.MessageTriggerEngine
import com.example.domain.OngoingSessionPolicy
import com.example.domain.ServerClock
import com.example.network.OfficialLmsCookieJar
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ServerClockAndLateGreetingTest {

    private val minute = 60_000L
    private val hour = 60 * minute

    private fun gmtMillis(year: Int, month1Based: Int, day: Int, hour24: Int, min: Int, sec: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("GMT")).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month1Based - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour24)
            set(Calendar.MINUTE, min)
            set(Calendar.SECOND, sec)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `parses HTTP Date headers and computes positive and negative server clock offsets`() {
        val serverTime = gmtMillis(2026, 12, 27, 12, 0, 0)
        assertEquals(serverTime, ServerClock.parseHttpDateMillis("Sun, 27 Dec 2026 12:00:00 GMT"))
        assertEquals(serverTime, ServerClock.parseHttpDateMillis("Sunday, 27-Dec-26 12:00:00 GMT"))
        assertEquals(serverTime, ServerClock.parseHttpDateMillis("Sun Dec 27 12:00:00 2026"))

        // Positive offset: server is 15 minutes ahead of device
        var deviceNow = serverTime - 15 * minute
        val clockAhead = ServerClock(deviceClock = { deviceNow })
        assertTrue(clockAhead.updateFromDateHeader("Sun, 27 Dec 2026 12:00:00 GMT"))
        assertTrue(clockAhead.isSynced())
        assertEquals(15 * minute, clockAhead.currentOffsetMillis())
        assertEquals(serverTime, clockAhead.adjustedNowMillis())

        // Negative offset: server is 20 minutes behind device
        deviceNow = serverTime + 20 * minute
        val clockBehind = ServerClock(deviceClock = { deviceNow })
        assertTrue(clockBehind.updateFromDateHeader("Sun, 27 Dec 2026 12:00:00 GMT"))
        assertTrue(clockBehind.isSynced())
        assertEquals(-20 * minute, clockBehind.currentOffsetMillis())
        assertEquals(serverTime, clockBehind.adjustedNowMillis())
    }

    @Test
    fun `missing or invalid Date header falls back safely to device clock without crashing`() {
        val deviceNow = gmtMillis(2026, 12, 27, 10, 0, 0)
        val clock = ServerClock(deviceClock = { deviceNow })

        assertNull(ServerClock.parseHttpDateMillis(null))
        assertNull(ServerClock.parseHttpDateMillis(""))
        assertNull(ServerClock.parseHttpDateMillis("   "))
        assertNull(ServerClock.parseHttpDateMillis("not-a-valid-date"))
        assertNull(ServerClock.parseHttpDateMillis("Thu, 01 Jan 1970 00:00:00 GMT"))

        assertFalse(clock.updateFromDateHeader(null))
        assertFalse(clock.updateFromDateHeader("invalid-header"))
        assertFalse(clock.isSynced())
        assertEquals(0L, clock.currentOffsetMillis())
        assertEquals(deviceNow, clock.adjustedNowMillis())

        // Once validly synced, a later bad/missing header must not corrupt the known offset
        assertTrue(clock.updateFromDateHeader("Sun, 27 Dec 2026 10:08:00 GMT"))
        assertEquals(8 * minute, clock.currentOffsetMillis())
        assertFalse(clock.updateFromDateHeader(null))
        assertFalse(clock.updateFromDateHeader("garbage"))
        assertEquals(8 * minute, clock.currentOffsetMillis())
    }

    @Test
    fun `cookie expiration uses server-adjusted clock instead of device clock`() {
        val lmsUrl = LmsUrlPolicy.OFFICIAL_CALENDAR_URL.toHttpUrl()
        val serverNow = gmtMillis(2026, 12, 27, 12, 0, 0)

        // Case 1: Device clock is 2h BEHIND server. Cookie expires at serverNow - 10m (already expired on server!).
        val deviceBehind = serverNow - 2 * hour
        val clockServerAhead = ServerClock(deviceClock = { deviceBehind })
        assertTrue(clockServerAhead.updateFromDateHeader("Sun, 27 Dec 2026 12:00:00 GMT"))
        val jar1 = OfficialLmsCookieJar(clockServerAhead)
        val expiredOnServerCookie = Cookie.Builder()
            .hostOnlyDomain(LmsUrlPolicy.OFFICIAL_LMS_HOST)
            .path("/")
            .name("SESSIONID")
            .value("stale_token")
            .expiresAt(serverNow - 10 * minute)
            .secure()
            .build()
        jar1.saveFromResponse(lmsUrl, listOf(expiredOnServerCookie))
        // Must be dropped using server-adjusted clock even though device clock thinks it has 1h50m left!
        assertTrue(jar1.loadForRequest(lmsUrl).isEmpty())
        assertTrue(jar1.getAllOfficialCookies().isEmpty())

        // Case 2: Device clock is 2h AHEAD of server. Cookie expires at serverNow + 30m (still valid on server!).
        val deviceAhead = serverNow + 2 * hour
        val clockServerBehind = ServerClock(deviceClock = { deviceAhead })
        assertTrue(clockServerBehind.updateFromDateHeader("Sun, 27 Dec 2026 12:00:00 GMT"))
        val jar2 = OfficialLmsCookieJar(clockServerBehind)
        val validOnServerCookie = Cookie.Builder()
            .hostOnlyDomain(LmsUrlPolicy.OFFICIAL_LMS_HOST)
            .path("/")
            .name("SESSIONID")
            .value("fresh_token")
            .expiresAt(serverNow + 30 * minute)
            .secure()
            .build()
        jar2.saveFromResponse(lmsUrl, listOf(validOnServerCookie))
        // Must be kept alive using server-adjusted clock even though device clock thinks it expired 1h30m ago!
        val loaded = jar2.loadForRequest(lmsUrl)
        assertEquals(1, loaded.size)
        assertEquals("fresh_token", loaded[0].value)
    }

    @Test
    fun `ten-minute boundary uses server clock and defaults late greeting prompt to No`() {
        val classStart = gmtMillis(2026, 12, 27, 10, 0, 0)
        // Device clock is stuck at 10:02 (looks on-time!), while server clock varies
        val deviceStuck = classStart + 2 * minute

        // Server says 10:09:59 -> NOT late (on-time auto-send unchanged)
        val clock959 = ServerClock(deviceClock = { deviceStuck })
        clock959.restoreOffset((classStart + 9 * minute + 59_000L) - deviceStuck)
        assertFalse(OngoingSessionPolicy.isLateJoinWithServerClock(classStart, clock959))

        // Server says exactly 10:10:00 -> late boundary (no auto-send, prompt with default No)
        val clock1000 = ServerClock(deviceClock = { deviceStuck })
        clock1000.restoreOffset((classStart + 10 * minute) - deviceStuck)
        assertTrue(OngoingSessionPolicy.isLateJoinWithServerClock(classStart, clock1000))

        // Server says 10:10:01 and 10:15:00 -> strictly past 10 minutes (no auto-send, prompt with default No)
        val clock1001 = ServerClock(deviceClock = { deviceStuck })
        clock1001.restoreOffset((classStart + 10 * minute + 1_000L) - deviceStuck)
        assertTrue(OngoingSessionPolicy.isLateJoinWithServerClock(classStart, clock1001))

        val clock1015 = ServerClock(deviceClock = { deviceStuck })
        clock1015.restoreOffset((classStart + 15 * minute) - deviceStuck)
        assertTrue(OngoingSessionPolicy.isLateJoinWithServerClock(classStart, clock1015))

        // Verify LateJoinGreetingController defaults to decline and requires explicit approval
        val controller = LateJoinGreetingController()
        controller.reset(isLateJoin = true)
        assertTrue(controller.isDefaultDecline())
        assertEquals(
            LateGreetingDecision.PROMPT_USER,
            controller.evaluateOnConnected(
                isLateJoin = true,
                greetingEnabled = true,
                alreadySent = false,
                sessionClosed = false
            )
        )
        assertTrue(controller.isPromptVisible())
        assertFalse(controller.isApproved())
    }

    @Test
    fun `late join approve sends greeting once decline sends nothing and closing stays enabled`() {
        val classStart = gmtMillis(2026, 12, 27, 10, 0, 0)
        val classEnd = classStart + 2 * hour
        val serverClock = ServerClock(deviceClock = { classStart + 12 * minute })
        val greetingEnabled = true

        // Decline path: greeting NOT sent, but closing message MUST stay enabled and fire!
        val declineController = LateJoinGreetingController()
        declineController.reset(isLateJoin = true)
        val declineEngine = MessageTriggerEngine(classId = "cls_late_decline", endTimeMillis = classEnd)

        assertEquals(
            LateGreetingDecision.PROMPT_USER,
            declineController.evaluateOnConnected(
                isLateJoin = true,
                greetingEnabled = greetingEnabled,
                alreadySent = false,
                sessionClosed = false
            )
        )
        declineController.onDecline()
        assertFalse(declineEngine.isGreetingSent())
        assertEquals(
            LateGreetingDecision.SKIP,
            declineController.evaluateOnConnected(
                isLateJoin = true,
                greetingEnabled = greetingEnabled,
                alreadySent = false,
                sessionClosed = false
            )
        )
        // Closing by chat stays ON!
        val closingByChat = declineEngine.onChatMessageReceived(
            messageId = "m1",
            senderName = "دانشجو",
            text = "خسته نباشید",
            isSelf = false,
            greetingEnabled = greetingEnabled
        )
        assertTrue(closingByChat is MessageDecision.Send)
        assertEquals(MessageKind.CLOSING_BY_CHAT, (closingByChat as MessageDecision.Send).kind)
        assertEquals(MessageTriggerEngine.CLOSING_MESSAGE, closingByChat.text)
        assertTrue(declineEngine.isClosingSent())

        // Closing by server-adjusted time also stays ON on a fresh late-declined session!
        val declineByTimeEngine = MessageTriggerEngine(classId = "cls_late_time", endTimeMillis = classEnd)
        assertTrue(declineByTimeEngine.onClockTick(classEnd - minute, greetingEnabled) is MessageDecision.None)
        val closingByTime = declineByTimeEngine.onClockTick(classEnd, greetingEnabled)
        assertTrue(closingByTime is MessageDecision.Send)
        assertEquals(MessageKind.CLOSING_BY_TIME, (closingByTime as MessageDecision.Send).kind)
        assertTrue(declineByTimeEngine.isClosingSent())
        assertFalse(declineByTimeEngine.isGreetingSent())

        // Approve path: sends exact greeting strictly ONCE, double-tap blocked
        val approveController = LateJoinGreetingController()
        approveController.reset(isLateJoin = true)
        val approveEngine = MessageTriggerEngine(classId = "cls_late_ok", endTimeMillis = classEnd)
        assertTrue(approveController.onApprove(sessionClosed = false))
        assertFalse(approveController.onApprove(sessionClosed = false))
        val sent = approveEngine.onSessionConnected(greetingEnabled)
        assertNotNull(sent)
        assertTrue(sent is MessageDecision.Send)
        assertEquals(MessageTriggerEngine.GREETING_MESSAGE, (sent as MessageDecision.Send).text)
        assertTrue(approveEngine.isGreetingSent())
        assertTrue(approveEngine.onSessionConnected(greetingEnabled) is MessageDecision.DuplicateBlocked)
    }

    @Test
    fun `on-time join greeting remains unchanged and auto-sends without prompt`() {
        val classStart = gmtMillis(2026, 12, 27, 10, 0, 0)
        val serverClock = ServerClock(deviceClock = { classStart + 2 * minute })
        val isLate = OngoingSessionPolicy.isLateJoinWithServerClock(classStart, serverClock)
        assertFalse(isLate)

        val controller = LateJoinGreetingController()
        controller.reset(isLateJoin = isLate)
        assertFalse(controller.isDefaultDecline())
        assertEquals(
            LateGreetingDecision.AUTO_SEND,
            controller.evaluateOnConnected(
                isLateJoin = isLate,
                greetingEnabled = true,
                alreadySent = false,
                sessionClosed = false
            )
        )
        assertFalse(controller.isPromptVisible())

        val engine = MessageTriggerEngine("cls_ontime", classStart + 2 * hour)
        val decision = engine.onSessionConnected(greetingEnabled = true)
        assertTrue(decision is MessageDecision.Send)
        assertEquals(MessageTriggerEngine.GREETING_MESSAGE, (decision as MessageDecision.Send).text)
        assertTrue(engine.isGreetingSent())
        assertTrue(engine.onSessionConnected(greetingEnabled = true) is MessageDecision.DuplicateBlocked)
    }
}
