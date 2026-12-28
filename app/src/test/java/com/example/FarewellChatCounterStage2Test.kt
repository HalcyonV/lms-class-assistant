package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.LocalRepository
import com.example.domain.ChatMessageMode
import com.example.domain.ClassSession
import com.example.domain.FarewellChatCounter
import com.example.domain.FarewellSettings
import com.example.domain.FarewellTriggerDecision
import com.example.domain.LmsCalendarParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FarewellChatCounterStage2Test {

    private val joinTime = 1_760_000_000_000L
    private val defaultSettings = FarewellSettings() // AUTO, "خسته نباشید", 3 distinct, 60s
    private val hex = "aa11bb22cc33dd44ee55ff6677889900"

    @Test
    fun `spam from one person counts strictly once even across keywords and Arabic name variants`() {
        val counter = FarewellChatCounter(initialJoinedAtMillis = joinTime)

        val d1 = counter.onChatMessageReceived(
            messageId = "m1",
            senderId = null,
            senderName = "علي رضایی",
            text = "خسته نباشید",
            receivedAtMillis = joinTime + 1_000L,
            isSelf = false,
            isInstructor = false,
            settings = defaultSettings
        )
        assertTrue(d1 is FarewellTriggerDecision.Counted)
        assertEquals(1, (d1 as FarewellTriggerDecision.Counted).distinctSenderCount)

        // Same person with Persian Yeh and different keyword
        val d2 = counter.onChatMessageReceived(
            messageId = "m2",
            senderId = null,
            senderName = "علی رضایی",
            text = "خداقوت",
            receivedAtMillis = joinTime + 5_000L,
            isSelf = false,
            isInstructor = false,
            settings = defaultSettings
        )
        assertTrue(d2 is FarewellTriggerDecision.Counted)
        assertEquals(1, (d2 as FarewellTriggerDecision.Counted).distinctSenderCount)

        // Same person spamming 3rd time
        val d3 = counter.onChatMessageReceived(
            messageId = "m3",
            senderId = null,
            senderName = "علی  رضایی",
            text = "ممنون استاد",
            receivedAtMillis = joinTime + 10_000L,
            isSelf = false,
            isInstructor = false,
            settings = defaultSettings
        )
        assertTrue(d3 is FarewellTriggerDecision.Counted)
        assertEquals(1, (d3 as FarewellTriggerDecision.Counted).distinctSenderCount)

        // Same senderId with changed display name still counts once
        val idCounter = FarewellChatCounter(initialJoinedAtMillis = joinTime)
        val id1 = idCounter.onChatMessageReceived(
            messageId = "s1",
            senderId = "user-42",
            senderName = "سارا",
            text = "خداقوت",
            receivedAtMillis = joinTime + 1_000L,
            isSelf = false,
            isInstructor = false,
            settings = defaultSettings
        )
        val id2 = idCounter.onChatMessageReceived(
            messageId = "s2",
            senderId = "USER-42",
            senderName = "سارا احمدی",
            text = "خسته نباشید",
            receivedAtMillis = joinTime + 2_000L,
            isSelf = false,
            isInstructor = false,
            settings = defaultSettings
        )
        assertEquals(1, (id1 as FarewellTriggerDecision.Counted).distinctSenderCount)
        assertEquals(1, (id2 as FarewellTriggerDecision.Counted).distinctSenderCount)
    }

    @Test
    fun `spread-out messages outside sliding window do not accumulate or trigger`() {
        val counter = FarewellChatCounter(initialJoinedAtMillis = joinTime)

        // t=0s: sender 1
        assertEquals(
            1,
            (counter.onChatMessageReceived("m1", "u1", "نفر اول", "خداقوت", joinTime + 0L, false, false, settings = defaultSettings)
                as FarewellTriggerDecision.Counted).distinctSenderCount
        )
        // t=30s: sender 2 (window has u1, u2 -> 2)
        assertEquals(
            2,
            (counter.onChatMessageReceived("m2", "u2", "نفر دوم", "خدا قوت", joinTime + 30_000L, false, false, settings = defaultSettings)
                as FarewellTriggerDecision.Counted).distinctSenderCount
        )
        // t=61s: sender 3 -> u1 expired (61s > 60s), so window only has {u2, u3} -> 2, NOT 3!
        val d3 = counter.onChatMessageReceived("m3", "u3", "نفر سوم", "خسته نباشید", joinTime + 61_000L, false, false, settings = defaultSettings)
        assertTrue(d3 is FarewellTriggerDecision.Counted)
        assertEquals(2, (d3 as FarewellTriggerDecision.Counted).distinctSenderCount)

        // t=95s: sender 4 -> u2 expired (95s - 30s = 65s > 60s), so window only has {u3, u4} -> 2, NOT 3!
        val d4 = counter.onChatMessageReceived("m4", "u4", "نفر چهارم", "ممنون استاد", joinTime + 95_000L, false, false, settings = defaultSettings)
        assertTrue(d4 is FarewellTriggerDecision.Counted)
        assertEquals(2, (d4 as FarewellTriggerDecision.Counted).distinctSenderCount)

        assertFalse(counter.isFarewellSent())

        // Respects configurable shorter window & custom count from Stage 1
        val custom = FarewellSettings(mode = ChatMessageMode.AUTO, messageText = "سپاس", requiredDistinctSenders = 2, windowSeconds = 15)
        val customCounter = FarewellChatCounter(initialJoinedAtMillis = joinTime)
        customCounter.onChatMessageReceived("c1", "a", "الف", "خداقوت", joinTime + 0L, false, false, settings = custom)
        val c2Late = customCounter.onChatMessageReceived("c2", "b", "ب", "خداقوت", joinTime + 16_000L, false, false, settings = custom)
        assertTrue(c2Late is FarewellTriggerDecision.Counted)
        assertEquals(1, (c2Late as FarewellTriggerDecision.Counted).distinctSenderCount)
        val c3InWindow = customCounter.onChatMessageReceived("c3", "c", "ج", "خداقوت", joinTime + 30_000L, false, false, settings = custom)
        assertTrue(c3InWindow is FarewellTriggerDecision.Send)
        assertEquals("سپاس", (c3InWindow as FarewellTriggerDecision.Send).text)
    }

    @Test
    fun `long messages with more than 6 words are not counted while 6 words or fewer are counted`() {
        val counter = FarewellChatCounter(initialJoinedAtMillis = joinTime)

        val sevenWords = "استاد خیلی ممنون از کلاس امروز خسته نباشید" // 8 words
        val exactSeven = "ببخشید استاد لطفا تمرین را خسته نباشید" // 7 words
        val exactSix = "سلام استاد گرامی خیلی ممنون استاد" // 6 words

        assertEquals(8, FarewellChatCounter.countWords(sevenWords))
        assertEquals(7, FarewellChatCounter.countWords(exactSeven))
        assertEquals(6, FarewellChatCounter.countWords(exactSix))
        assertNull(FarewellChatCounter.findMatchingKeyword(sevenWords))
        assertNull(FarewellChatCounter.findMatchingKeyword(exactSeven))
        assertNotNull(FarewellChatCounter.findMatchingKeyword(exactSix))

        assertTrue(
            counter.onChatMessageReceived("l1", "u1", "علی", sevenWords, joinTime + 1_000L, false, false, settings = defaultSettings)
                is FarewellTriggerDecision.Ignored
        )
        assertTrue(
            counter.onChatMessageReceived("l2", "u2", "رضا", exactSeven, joinTime + 2_000L, false, false, settings = defaultSettings)
                is FarewellTriggerDecision.Ignored
        )
        assertEquals(0, counter.currentDistinctCount(joinTime + 3_000L, defaultSettings.windowMillis))

        val countedSix = counter.onChatMessageReceived("l3", "u3", "سارا", exactSix, joinTime + 4_000L, false, false, settings = defaultSettings)
        assertTrue(countedSix is FarewellTriggerDecision.Counted)
        assertEquals(1, (countedSix as FarewellTriggerDecision.Counted).distinctSenderCount)
    }

    @Test
    fun `pre-join own and instructor messages are never counted`() {
        val counter = FarewellChatCounter(initialJoinedAtMillis = joinTime)

        // Explicit pre-join flag
        assertTrue(
            counter.onChatMessageReceived(
                "p1", "u1", "علی", "خسته نباشید", joinTime + 5_000L,
                isSelf = false, isInstructor = false, isPreJoin = true, settings = defaultSettings
            ) is FarewellTriggerDecision.Ignored
        )
        // Timestamp strictly before joinTime
        assertTrue(
            counter.onChatMessageReceived(
                "p2", "u2", "رضا", "خداقوت", joinTime - 1_000L,
                isSelf = false, isInstructor = false, isPreJoin = false, settings = defaultSettings
            ) is FarewellTriggerDecision.Ignored
        )
        // Teacher / instructor message
        assertTrue(
            counter.onChatMessageReceived(
                "t1", "teacher", "استاد", "خسته نباشید", joinTime + 2_000L,
                isSelf = false, isInstructor = true, settings = defaultSettings
            ) is FarewellTriggerDecision.Ignored
        )
        // Current user's own non-farewell message
        assertTrue(
            counter.onChatMessageReceived(
                "me0", "me", "من", "سوال دارم", joinTime + 3_000L,
                isSelf = true, isInstructor = false, settings = defaultSettings
            ) is FarewellTriggerDecision.Ignored
        )

        assertEquals(0, counter.currentDistinctCount(joinTime + 6_000L, defaultSettings.windowMillis))
        assertFalse(counter.isFarewellSent())
    }

    @Test
    fun `Persian normalization variants and all four required keywords match`() {
        // Each required keyword
        assertEquals("خسته نباشید", FarewellChatCounter.findMatchingKeyword("خسته نباشید"))
        assertEquals("خداقوت", FarewellChatCounter.findMatchingKeyword("خداقوت"))
        assertEquals("خدا قوت", FarewellChatCounter.findMatchingKeyword("خدا قوت"))
        assertEquals("ممنون استاد", FarewellChatCounter.findMatchingKeyword("ممنون استاد"))

        // Arabic variants (ي/ك/ة), ZWNJ, extra spaces, diacritics, punctuation
        assertEquals("خسته نباشید", FarewellChatCounter.findMatchingKeyword("خَستِة   نَبَاشِيد!!!"))
        assertEquals("خسته نباشید", FarewellChatCounter.findMatchingKeyword("خسته‌نباشید"))
        assertEquals("خدا قوت", FarewellChatCounter.findMatchingKeyword("خدا   قوت،"))
        assertEquals("ممنون استاد", FarewellChatCounter.findMatchingKeyword("ممنون‌استاد؟"))
        assertEquals("خداقوت", FarewellChatCounter.findMatchingKeyword("خداقوت!"))
    }

    @Test
    fun `threshold of 3 distinct people inside window triggers exactly once and handles CONFIRM and OFF`() {
        val counter = FarewellChatCounter(initialJoinedAtMillis = joinTime)

        val r1 = counter.onChatMessageReceived("m1", "u1", "علی", "خسته نباشید", joinTime + 0L, false, false, settings = defaultSettings)
        val r2 = counter.onChatMessageReceived("m2", "u2", "سارا", "خداقوت", joinTime + 30_000L, false, false, settings = defaultSettings)
        // Exact boundary 60_000ms -> still inside window
        val r3 = counter.onChatMessageReceived("m3", "u3", "مهدی", "ممنون استاد", joinTime + 60_000L, false, false, settings = defaultSettings)
        val r4 = counter.onChatMessageReceived("m4", "u4", "زهرا", "خدا قوت", joinTime + 62_000L, false, false, settings = defaultSettings)

        assertTrue(r1 is FarewellTriggerDecision.Counted)
        assertTrue(r2 is FarewellTriggerDecision.Counted)
        assertTrue(r3 is FarewellTriggerDecision.Send)
        assertEquals("خسته نباشید", (r3 as FarewellTriggerDecision.Send).text)
        assertEquals(3, r3.distinctSenderCount)
        assertTrue(r4 is FarewellTriggerDecision.DuplicateBlocked)
        assertTrue(counter.isFarewellSent())

        // CONFIRM mode emits NeedsConfirmation once and does not spam while pending
        val confirmSettings = defaultSettings.copy(mode = ChatMessageMode.CONFIRM)
        val confirmCounter = FarewellChatCounter(initialJoinedAtMillis = joinTime)
        confirmCounter.onChatMessageReceived("c1", "u1", "علی", "خداقوت", joinTime + 1_000L, false, false, settings = confirmSettings)
        confirmCounter.onChatMessageReceived("c2", "u2", "سارا", "خداقوت", joinTime + 2_000L, false, false, settings = confirmSettings)
        val c3 = confirmCounter.onChatMessageReceived("c3", "u3", "مهدی", "خداقوت", joinTime + 3_000L, false, false, settings = confirmSettings)
        val c4 = confirmCounter.onChatMessageReceived("c4", "u4", "زهرا", "خداقوت", joinTime + 4_000L, false, false, settings = confirmSettings)
        assertTrue(c3 is FarewellTriggerDecision.NeedsConfirmation)
        assertTrue(c4 is FarewellTriggerDecision.Counted)
        assertEquals(4, (c4 as FarewellTriggerDecision.Counted).distinctSenderCount)
        assertTrue(confirmCounter.onConfirmationApproved())
        assertTrue(confirmCounter.isFarewellSent())
        assertFalse(confirmCounter.onConfirmationApproved())

        // OFF mode never triggers
        val offSettings = defaultSettings.copy(mode = ChatMessageMode.OFF)
        val offCounter = FarewellChatCounter(initialJoinedAtMillis = joinTime)
        offCounter.onChatMessageReceived("o1", "u1", "علی", "خداقوت", joinTime + 1_000L, false, false, settings = offSettings)
        offCounter.onChatMessageReceived("o2", "u2", "سارا", "خداقوت", joinTime + 2_000L, false, false, settings = offSettings)
        val o3 = offCounter.onChatMessageReceived("o3", "u3", "مهدی", "خداقوت", joinTime + 3_000L, false, false, settings = offSettings)
        assertTrue(o3 is FarewellTriggerDecision.Ignored)
        assertFalse(offCounter.isFarewellSent())
    }

    @Test
    fun `manual farewell send by user persists Stage 1 flag and suppresses later automatic send across restart`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "stage2_manual_farewell_persist.db"
        context.deleteDatabase(dbName)
        try {
            val session = ClassSession(
                id = LmsCalendarParser.stableSessionIdFromHex(hex),
                title = "سیستم‌های عامل",
                startTimeMillis = joinTime,
                endTimeMillis = joinTime + 90 * 60_000L,
                joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hex/15"
            )

            // Process 1: user manually sends farewell
            val db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            val repo1 = LocalRepository(db1)
            val counter1 = FarewellChatCounter(initialJoinedAtMillis = joinTime)
            assertTrue(
                counter1.recordUserSentMessageDurable(
                    repository = repo1,
                    session = session,
                    text = "خداقوت",
                    settings = defaultSettings,
                    nowMillis = joinTime + 50 * 60_000L
                )
            )
            assertTrue(counter1.isFarewellSent())

            // Even 3 distinct classmates saying farewell later in the same session are blocked
            counter1.onChatMessageReceived("m1", "u1", "علی", "خداقوت", joinTime + 51 * 60_000L, false, false, settings = defaultSettings)
            counter1.onChatMessageReceived("m2", "u2", "سارا", "خداقوت", joinTime + 51 * 60_000L + 1_000L, false, false, settings = defaultSettings)
            val blockedSameProcess = counter1.onChatMessageReceived("m3", "u3", "رضا", "خسته نباشید", joinTime + 51 * 60_000L + 2_000L, false, false, settings = defaultSettings)
            assertTrue(blockedSameProcess is FarewellTriggerDecision.DuplicateBlocked)
            db1.close()

            // Process 2 (simulated restart + rejoin)
            val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            try {
                val repo2 = LocalRepository(db2)
                val persisted = repo2.getSessionMessageFlags(session)
                assertTrue(persisted.farewellSent)

                val counter2 = FarewellChatCounter(
                    initialFarewellSent = persisted.farewellSent,
                    initialJoinedAtMillis = joinTime
                )
                val blockedAfterRestart = counter2.onChatMessageReceived(
                    "m4", "u4", "مینا", "ممنون استاد",
                    joinTime + 55 * 60_000L, false, false, settings = defaultSettings
                )
                assertTrue(blockedAfterRestart is FarewellTriggerDecision.DuplicateBlocked)
            } finally {
                db2.close()
            }
        } finally {
            context.deleteDatabase(dbName)
        }
    }
}
