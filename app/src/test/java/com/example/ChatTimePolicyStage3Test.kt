package com.example

import com.example.domain.ChatMessageMode
import com.example.domain.ChatTimePolicy
import com.example.domain.ClassSession
import com.example.domain.FarewellChatCounter
import com.example.domain.FarewellSettings
import com.example.domain.FarewellTriggerDecision
import com.example.domain.GreetingSettings
import com.example.domain.ServerClock
import com.example.domain.TimeAwareChatAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTimePolicyStage3Test {

    private val min = 60_000L
    private val start = 1_760_000_000_000L
    private val end90 = start + 90 * min
    private val hex = "1234567890abcdef1234567890abcdef"

    private val baseSession = ClassSession(
        id = "cls_stage3",
        title = "ساختمان داده",
        startTimeMillis = start,
        endTimeMillis = end90,
        joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hex/10"
    )

    private fun syncedClockAt(serverNowMillis: Long, deviceNowMillis: Long = serverNowMillis): ServerClock {
        return ServerClock(deviceClock = { deviceNowMillis }).apply {
            restoreOffset(serverNowMillis - deviceNowMillis, markSynced = true)
        }
    }

    private fun consensusDecision(text: String = "خداقوت", count: Int = 3): FarewellTriggerDecision =
        FarewellTriggerDecision.Send(
            text = text,
            distinctSenderCount = count,
            matchedKeyword = "خداقوت",
            reason = "تکمیل حد نصاب ($count نفر)"
        )

    @Test
    fun `greeting auto inside first 10 minutes and confirmation-only after 10 minutes`() {
        val settings = GreetingSettings() // AUTO, 10m, lateMode = CONFIRM

        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, syncedClockAt(start - 3 * min))
                is TimeAwareChatAction.AutoSend
        )
        val atStart = ChatTimePolicy.evaluateGreeting(baseSession, settings, syncedClockAt(start))
        assertTrue(atStart is TimeAwareChatAction.AutoSend)
        assertEquals("سلام استاد وقتتون بخیر", (atStart as TimeAwareChatAction.AutoSend).text)

        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, syncedClockAt(start + 9 * min + 59_000L))
                is TimeAwareChatAction.AutoSend
        )
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, syncedClockAt(start + 10 * min))
                is TimeAwareChatAction.RequestConfirmation
        )
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, syncedClockAt(start + 30 * min))
                is TimeAwareChatAction.RequestConfirmation
        )
    }

    @Test
    fun `greeting blocked outside allowed window and never auto-sends with unknown start or unsynced clock`() {
        val settings = GreetingSettings()

        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, syncedClockAt(start - 4 * min))
                is TimeAwareChatAction.Suppressed
        )
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, syncedClockAt(end90))
                is TimeAwareChatAction.Suppressed
        )
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, syncedClockAt(end90 + 10 * min))
                is TimeAwareChatAction.Suppressed
        )

        val unknownStart = baseSession.copy(startTimeMillis = 0L, endTimeMillis = 0L)
        assertTrue(
            ChatTimePolicy.evaluateGreeting(unknownStart, settings, syncedClockAt(start))
                is TimeAwareChatAction.RequestConfirmation
        )

        val unsyncedClock = ServerClock(deviceClock = { start + 2 * min })
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, unsyncedClock)
                is TimeAwareChatAction.RequestConfirmation
        )
    }

    @Test
    fun `early-ending class at minute 40 of 90 activates farewell strictly per mode`() {
        val minute40 = start + 40 * min // 50 minutes before scheduled end!
        val autoSettings = FarewellSettings(mode = ChatMessageMode.AUTO, requiredDistinctSenders = 3, windowSeconds = 60)
        val confirmSettings = autoSettings.copy(mode = ChatMessageMode.CONFIRM)
        val offSettings = autoSettings.copy(mode = ChatMessageMode.OFF)

        // Feed 3 distinct students through the real Stage 2 counter at minute 40
        val autoCounter = FarewellChatCounter(initialJoinedAtMillis = start)
        autoCounter.onChatMessageReceived("a1", "u1", "علی", "خسته نباشید", minute40, false, false, settings = autoSettings)
        autoCounter.onChatMessageReceived("a2", "u2", "سارا", "خداقوت", minute40 + 10_000L, false, false, settings = autoSettings)
        val autoTrigger = autoCounter.onChatMessageReceived("a3", "u3", "مهدی", "ممنون استاد", minute40 + 20_000L, false, false, settings = autoSettings)
        assertTrue(autoTrigger is FarewellTriggerDecision.Send)

        // AUTO mode sends immediately even though 50 min remain on schedule
        val autoAction = ChatTimePolicy.evaluateFarewell(
            session = baseSession,
            settings = autoSettings,
            serverClock = syncedClockAt(minute40 + 20_000L),
            counterDecision = autoTrigger
        )
        assertTrue(autoAction is TimeAwareChatAction.AutoSend)
        assertEquals("خسته نباشید", (autoAction as TimeAwareChatAction.AutoSend).text)

        // CONFIRM mode asks user at minute 40
        val confirmCounter = FarewellChatCounter(initialJoinedAtMillis = start)
        confirmCounter.onChatMessageReceived("c1", "u1", "علی", "خسته نباشید", minute40, false, false, settings = confirmSettings)
        confirmCounter.onChatMessageReceived("c2", "u2", "سارا", "خداقوت", minute40 + 10_000L, false, false, settings = confirmSettings)
        val confirmTrigger = confirmCounter.onChatMessageReceived("c3", "u3", "مهدی", "ممنون استاد", minute40 + 20_000L, false, false, settings = confirmSettings)
        assertTrue(confirmTrigger is FarewellTriggerDecision.NeedsConfirmation)

        val confirmAction = ChatTimePolicy.evaluateFarewell(
            session = baseSession,
            settings = confirmSettings,
            serverClock = syncedClockAt(minute40 + 20_000L),
            counterDecision = confirmTrigger
        )
        assertTrue(confirmAction is TimeAwareChatAction.RequestConfirmation)

        // OFF mode suppresses completely at minute 40
        val offAction = ChatTimePolicy.evaluateFarewell(
            session = baseSession,
            settings = offSettings,
            serverClock = syncedClockAt(minute40 + 20_000L),
            counterDecision = autoTrigger
        )
        assertTrue(offAction is TimeAwareChatAction.Suppressed)
    }

    @Test
    fun `farewell with unknown end time activates strictly from consensus without 45 minute minimum`() {
        val unknownEnd = baseSession.copy(endTimeMillis = 0L)
        val noTimes = baseSession.copy(startTimeMillis = 0L, endTimeMillis = 0L)
        val autoSettings = FarewellSettings(mode = ChatMessageMode.AUTO)
        val confirmSettings = FarewellSettings(mode = ChatMessageMode.CONFIRM)

        // Only 15 minutes elapsed, unknown end time -> still fires per mode once consensus is reached
        assertTrue(
            ChatTimePolicy.evaluateFarewell(
                session = unknownEnd,
                settings = autoSettings,
                serverClock = syncedClockAt(start + 15 * min),
                counterDecision = consensusDecision()
            ) is TimeAwareChatAction.AutoSend
        )
        assertTrue(
            ChatTimePolicy.evaluateFarewell(
                session = noTimes,
                settings = autoSettings,
                serverClock = syncedClockAt(start + 10 * min),
                counterDecision = consensusDecision(),
                joinedAtMillis = start
            ) is TimeAwareChatAction.AutoSend
        )
        assertTrue(
            ChatTimePolicy.evaluateFarewell(
                session = unknownEnd,
                settings = confirmSettings,
                serverClock = syncedClockAt(start + 15 * min),
                counterDecision = consensusDecision()
            ) is TimeAwareChatAction.RequestConfirmation
        )
    }

    @Test
    fun `farewell below threshold is suppressed and sent flags block duplicates`() {
        val belowThreshold = FarewellTriggerDecision.Counted(
            distinctSenderCount = 2,
            requiredCount = 3,
            matchedKeyword = "خداقوت",
            senderKey = "id:u2"
        )
        assertTrue(
            ChatTimePolicy.evaluateFarewell(
                session = baseSession,
                settings = FarewellSettings(mode = ChatMessageMode.AUTO),
                serverClock = syncedClockAt(end90 - 5 * min),
                counterDecision = belowThreshold
            ) is TimeAwareChatAction.Suppressed
        )

        // OFF mode suppresses both
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, GreetingSettings(mode = ChatMessageMode.OFF), syncedClockAt(start + 2 * min))
                is TimeAwareChatAction.Suppressed
        )
        assertTrue(
            ChatTimePolicy.evaluateFarewell(
                session = baseSession,
                settings = FarewellSettings(mode = ChatMessageMode.OFF),
                serverClock = syncedClockAt(end90 - 5 * min),
                counterDecision = consensusDecision()
            ) is TimeAwareChatAction.Suppressed
        )

        // Stage 1 persisted sent-flags still prevent duplicates
        assertTrue(
            ChatTimePolicy.evaluateGreeting(
                session = baseSession,
                settings = GreetingSettings(),
                serverClock = syncedClockAt(start + 2 * min),
                alreadySent = true
            ) is TimeAwareChatAction.DuplicateBlocked
        )
        assertTrue(
            ChatTimePolicy.evaluateFarewell(
                session = baseSession,
                settings = FarewellSettings(),
                serverClock = syncedClockAt(end90 - 5 * min),
                counterDecision = consensusDecision(),
                alreadySent = true
            ) is TimeAwareChatAction.DuplicateBlocked
        )
    }

    @Test
    fun `greeting still honors server time over skewed device clock`() {
        val serverAheadForGreeting = syncedClockAt(
            serverNowMillis = start + 14 * min,
            deviceNowMillis = start + 2 * min
        )
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, GreetingSettings(), serverAheadForGreeting)
                is TimeAwareChatAction.RequestConfirmation
        )
    }
}
