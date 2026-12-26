package com.example

import com.example.domain.MessageDecision
import com.example.domain.MessageKind
import com.example.domain.MessageTriggerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageTriggerEngineTest {

    @Test
    fun `sends exact greeting once on session connect and blocks duplicates`() {
        val engine = MessageTriggerEngine(classId = "c1", endTimeMillis = 10_000L)

        val first = engine.onSessionConnected(greetingEnabled = true)
        assertTrue(first is MessageDecision.Send)
        assertEquals("سلام استاد وقتتون بخیر", (first as MessageDecision.Send).text)
        assertEquals(MessageKind.GREETING, first.kind)

        val second = engine.onSessionConnected(greetingEnabled = true)
        assertTrue(second is MessageDecision.DuplicateBlocked)
    }

    @Test
    fun `ignores echoed exact greeting message even if isSelf flag is false`() {
        val engine = MessageTriggerEngine(classId = "c_echo", endTimeMillis = 10_000L)
        val echoed = engine.onChatMessageReceived(
            messageId = "m_echo",
            senderName = "کاربر",
            text = "سلام استاد وقتتون بخیر",
            isSelf = false,
            greetingEnabled = true
        )
        assertTrue(echoed is MessageDecision.None)
    }

    @Test
    fun `ignores unrelated chat and self messages`() {
        val engine = MessageTriggerEngine(classId = "c2", endTimeMillis = 10_000L)

        val normal = engine.onChatMessageReceived(
            messageId = "m1",
            senderName = "دانشجو",
            text = "صدا قطع شد استاد",
            isSelf = false,
            greetingEnabled = true
        )
        assertTrue(normal is MessageDecision.None)

        val ownMsg = engine.onChatMessageReceived(
            messageId = "m2",
            senderName = "شما",
            text = "خسته نباشید استاد",
            isSelf = true,
            greetingEnabled = true
        )
        assertTrue(ownMsg is MessageDecision.None)
    }

    @Test
    fun `triggers closing once on Arabic Yeh variant and blocks duplicate end-of-class send`() {
        val engine = MessageTriggerEngine(classId = "c3", endTimeMillis = 10_000L)

        val trigger = engine.onChatMessageReceived(
            messageId = "m3",
            senderName = "علی",
            text = "خیلی ممنون، خسته نباشيد", // Arabic Yeh ي
            isSelf = false,
            greetingEnabled = true
        )
        assertTrue(trigger is MessageDecision.Send)
        assertEquals("خسته نباشید استاد", (trigger as MessageDecision.Send).text)
        assertEquals(MessageKind.CLOSING_BY_CHAT, trigger.kind)

        // Another student says it again
        val secondChat = engine.onChatMessageReceived(
            messageId = "m4",
            senderName = "مریم",
            text = "خسته نباشید",
            isSelf = false,
            greetingEnabled = true
        )
        assertTrue(secondChat is MessageDecision.DuplicateBlocked)

        // Scheduled end time arrives later
        val atEnd = engine.onClockTick(nowMillis = 12_000L, greetingEnabled = true)
        assertTrue(atEnd is MessageDecision.DuplicateBlocked)
    }

    @Test
    fun `triggers closing at scheduled end time if no chat trigger arrived`() {
        val engine = MessageTriggerEngine(classId = "c4", endTimeMillis = 50_000L)

        val before = engine.onClockTick(nowMillis = 49_999L, greetingEnabled = true)
        assertTrue(before is MessageDecision.None)

        val atEnd = engine.onClockTick(nowMillis = 50_000L, greetingEnabled = true)
        assertTrue(atEnd is MessageDecision.Send)
        assertEquals("خسته نباشید استاد", (atEnd as MessageDecision.Send).text)
        assertEquals(MessageKind.CLOSING_BY_TIME, atEnd.kind)

        val afterChat = engine.onChatMessageReceived(
            messageId = "m5",
            senderName = "رضا",
            text = "خسته نباشید",
            isSelf = false,
            greetingEnabled = true
        )
        assertTrue(afterChat is MessageDecision.DuplicateBlocked)
    }

    @Test
    fun `respects disabled greeting toggle`() {
        val engine = MessageTriggerEngine(classId = "c5", endTimeMillis = 10_000L)

        val g = engine.onSessionConnected(greetingEnabled = false)
        assertTrue(g is MessageDecision.None)

        val c = engine.onChatMessageReceived("m6", "سارا", "خسته نباشید", false, greetingEnabled = false)
        assertTrue(c is MessageDecision.None)

        val e = engine.onClockTick(nowMillis = 15_000L, greetingEnabled = false)
        assertTrue(e is MessageDecision.None)
    }

    @Test
    fun `restoreFlags prevents duplicates after reconnect`() {
        val engine = MessageTriggerEngine(classId = "c6", endTimeMillis = 10_000L)
        engine.restoreFlags(greetingAlreadySent = true, closingAlreadySent = true)

        assertTrue(engine.onSessionConnected(greetingEnabled = true) is MessageDecision.DuplicateBlocked)
        assertTrue(engine.onClockTick(20_000L, greetingEnabled = true) is MessageDecision.DuplicateBlocked)
    }

    @Test
    fun `unknown end time never triggers fake clock-based closing`() {
        val engine = MessageTriggerEngine(classId = "c_unknown_end", endTimeMillis = 0L)
        assertTrue(engine.onClockTick(System.currentTimeMillis() + 999_999L, greetingEnabled = true) is MessageDecision.None)

        val byChat = engine.onChatMessageReceived(
            messageId = "m_end",
            senderName = "دانشجو",
            text = "خسته نباشید",
            isSelf = false,
            greetingEnabled = true
        )
        assertTrue(byChat is MessageDecision.Send)
        assertEquals("خسته نباشید استاد", (byChat as MessageDecision.Send).text)
    }

    @Test
    fun `simulated end reached respects toggle and sends exact closing once`() {
        val disabledEngine = MessageTriggerEngine(classId = "c_sim_off", endTimeMillis = 0L)
        assertTrue(disabledEngine.onSimulatedEndReached(greetingEnabled = false) is MessageDecision.None)

        val engine = MessageTriggerEngine(classId = "c_sim_end", endTimeMillis = 0L)
        val first = engine.onSimulatedEndReached(greetingEnabled = true)
        assertTrue(first is MessageDecision.Send)
        assertEquals("خسته نباشید استاد", (first as MessageDecision.Send).text)
        assertEquals(MessageKind.CLOSING_BY_TIME, first.kind)

        val second = engine.onSimulatedEndReached(greetingEnabled = true)
        assertTrue(second is MessageDecision.DuplicateBlocked)
    }

    @Test
    fun `bottom navigation tabs contain only Schedule, Logs, and Settings`() {
        val tabs = com.example.domain.AppTab.entries
        assertEquals(3, tabs.size)
        assertEquals(
            listOf(
                com.example.domain.AppTab.SCHEDULE,
                com.example.domain.AppTab.LOGS,
                com.example.domain.AppTab.SETTINGS
            ),
            tabs
        )
        assertEquals(listOf("برنامه", "گزارش", "تنظیمات"), tabs.map { it.labelFa })
    }

    @Test
    fun `default diagnostic snapshot shows ready status and official testroom url`() {
        val text = com.example.domain.DiagnosticSnapshot(
            stageFa = "آماده",
            loginResultFa = "هنوز وارد نشده",
            extractedCount = 0,
            entryUrls = listOf(com.example.domain.LmsUrlPolicy.OFFICIAL_TEST_ROOM_URL)
        ).buildCopyableText()

        assertTrue(text.contains("آماده"))
        assertTrue(text.contains("هنوز وارد نشده"))
        assertTrue(text.contains("تعداد جلسات استخراج‌شده: 0"))
        assertTrue(text.contains("https://lms3.ui.ac.ir/jaam/testroom"))
        assertTrue(!text.contains("password", ignoreCase = true))
        assertTrue(!text.contains("cookie", ignoreCase = true))
    }
}

