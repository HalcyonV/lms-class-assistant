package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.LocalRepository
import com.example.data.SettingsStore
import com.example.domain.ChatMessageMode
import com.example.domain.ClassSession
import com.example.domain.FarewellSettings
import com.example.domain.GreetingSettings
import com.example.domain.LmsCalendarParser
import com.example.domain.MessageDecision
import com.example.domain.MessageTriggerEngine
import com.example.domain.NodeRoomSessionState
import com.example.domain.SessionMessageFlagKey
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChatMessageSettingsStage1Test {

    private val hexA = "11223344556677889900aabbccddeeff"
    private val hexB = "ffeeddccbbaa00998877665544332211"
    private val day1Start = 1_760_000_000_000L
    private val day2Start = day1Start + 24 * 60 * 60_000L

    @Test
    fun `defaults match exact Stage 1 greeting and farewell contract`() = runTest {
        val greeting = GreetingSettings()
        assertEquals(ChatMessageMode.AUTO, greeting.mode)
        assertEquals("سلام استاد وقتتون بخیر", greeting.messageText)
        assertEquals(10, greeting.autoWindowMinutes)
        assertEquals(ChatMessageMode.CONFIRM, greeting.lateMode)

        // Timing policy: AUTO during first 10 minutes, CONFIRM at/after 10 minutes
        val start = 1_760_000_000_000L
        assertEquals(ChatMessageMode.AUTO, greeting.effectiveMode(start, start - 2 * 60_000L))
        assertEquals(ChatMessageMode.AUTO, greeting.effectiveMode(start, start))
        assertEquals(ChatMessageMode.AUTO, greeting.effectiveMode(start, start + 9 * 60_000L + 59_000L))
        assertEquals(ChatMessageMode.CONFIRM, greeting.effectiveMode(start, start + 10 * 60_000L))
        assertEquals(ChatMessageMode.CONFIRM, greeting.effectiveMode(start, start + 25 * 60_000L))

        // Explicit OFF or CONFIRM overrides timing window unconditionally
        val offGreeting = greeting.copy(mode = ChatMessageMode.OFF)
        assertEquals(ChatMessageMode.OFF, offGreeting.effectiveMode(start, start + 60_000L))
        assertEquals(ChatMessageMode.OFF, offGreeting.effectiveMode(start, start + 20 * 60_000L))
        val confirmGreeting = greeting.copy(mode = ChatMessageMode.CONFIRM)
        assertEquals(ChatMessageMode.CONFIRM, confirmGreeting.effectiveMode(start, start + 60_000L))
        assertEquals(ChatMessageMode.CONFIRM, confirmGreeting.effectiveMode(start, start + 20 * 60_000L))

        val farewell = FarewellSettings()
        assertEquals(ChatMessageMode.AUTO, farewell.mode)
        assertEquals("خسته نباشید", farewell.messageText)
        assertEquals(3, farewell.requiredDistinctSenders)
        assertEquals(60, farewell.windowSeconds)
        assertEquals(60_000L, farewell.windowMillis)

        // Fresh SettingsStore exposes exact defaults
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)
        val loaded = store.getCurrent()
        assertEquals("سلام استاد وقتتون بخیر", loaded.greetingSettings.messageText)
        assertEquals(10, loaded.greetingSettings.autoWindowMinutes)
        assertEquals(ChatMessageMode.CONFIRM, loaded.greetingSettings.lateMode)
        assertEquals("خسته نباشید", loaded.farewellSettings.messageText)
        assertEquals(3, loaded.farewellSettings.requiredDistinctSenders)
        assertEquals(60, loaded.farewellSettings.windowSeconds)
    }

    @Test
    fun `greeting and farewell modes are completely independent`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)
        try {
            // Reset both to known baseline
            store.setGreetingSettings(GreetingSettings())
            store.setFarewellSettings(FarewellSettings())

            // Change greeting mode -> farewell must stay untouched
            store.setGreetingMode(ChatMessageMode.OFF)
            var current = store.getCurrent()
            assertEquals(ChatMessageMode.OFF, current.greetingSettings.mode)
            assertFalse(current.greetingEnabled)
            assertEquals(ChatMessageMode.AUTO, current.farewellSettings.mode)
            assertEquals("خسته نباشید", current.farewellSettings.messageText)
            assertEquals(3, current.farewellSettings.requiredDistinctSenders)
            assertEquals(60, current.farewellSettings.windowSeconds)

            // Change farewell mode -> greeting must stay OFF
            store.setFarewellMode(ChatMessageMode.CONFIRM)
            current = store.getCurrent()
            assertEquals(ChatMessageMode.CONFIRM, current.farewellSettings.mode)
            assertEquals(ChatMessageMode.OFF, current.greetingSettings.mode)
            assertFalse(current.greetingEnabled)

            // Change greeting to CONFIRM -> farewell must stay CONFIRM
            store.setGreetingMode(ChatMessageMode.CONFIRM)
            current = store.getCurrent()
            assertEquals(ChatMessageMode.CONFIRM, current.greetingSettings.mode)
            assertTrue(current.greetingEnabled)
            assertEquals(ChatMessageMode.CONFIRM, current.farewellSettings.mode)

            // Turn farewell OFF -> greeting must stay CONFIRM
            store.setFarewellMode(ChatMessageMode.OFF)
            current = store.getCurrent()
            assertEquals(ChatMessageMode.OFF, current.farewellSettings.mode)
            assertEquals(ChatMessageMode.CONFIRM, current.greetingSettings.mode)

            // Legacy setGreetingEnabled(false) must NOT alter farewell mode/settings
            store.setFarewellMode(ChatMessageMode.AUTO)
            store.setGreetingEnabled(false)
            current = store.getCurrent()
            assertEquals(ChatMessageMode.OFF, current.greetingSettings.mode)
            assertEquals(ChatMessageMode.AUTO, current.farewellSettings.mode)
        } finally {
            store.setGreetingSettings(GreetingSettings())
            store.setFarewellSettings(FarewellSettings())
        }
    }

    @Test
    fun `editable texts and configurable farewell count and window persist with safe sanitization`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)
        try {
            store.setGreetingMessageText("  سلام دکتر، روز بخیر  ")
            store.setFarewellMessageText("  سپاس و خداقوت  ")
            store.setFarewellRequiredDistinctSenders(5)
            store.setFarewellWindowSeconds(120)
            store.setGreetingAutoWindowMinutes(15)
            store.setGreetingLateMode(ChatMessageMode.OFF)

            val loaded = store.getCurrent()
            assertEquals("سلام دکتر، روز بخیر", loaded.greetingSettings.messageText)
            assertEquals("سپاس و خداقوت", loaded.farewellSettings.messageText)
            assertEquals(5, loaded.farewellSettings.requiredDistinctSenders)
            assertEquals(120, loaded.farewellSettings.windowSeconds)
            assertEquals(120_000L, loaded.farewellSettings.windowMillis)
            assertEquals(15, loaded.greetingSettings.autoWindowMinutes)
            assertEquals(ChatMessageMode.OFF, loaded.greetingSettings.lateMode)

            // Blank texts fall back to defaults cleanly
            store.setGreetingMessageText("   ")
            store.setFarewellMessageText("")
            val fallback = store.getCurrent()
            assertEquals("سلام استاد وقتتون بخیر", fallback.greetingSettings.messageText)
            assertEquals("خسته نباشید", fallback.farewellSettings.messageText)

            // Out-of-bounds thresholds clamp safely
            store.setFarewellRequiredDistinctSenders(0)
            store.setFarewellWindowSeconds(1)
            val minClamped = store.getCurrent()
            assertEquals(FarewellSettings.MIN_DISTINCT_SENDERS, minClamped.farewellSettings.requiredDistinctSenders)
            assertEquals(FarewellSettings.MIN_WINDOW_SECONDS, minClamped.farewellSettings.windowSeconds)

            store.setFarewellRequiredDistinctSenders(999)
            store.setFarewellWindowSeconds(9999)
            val maxClamped = store.getCurrent()
            assertEquals(FarewellSettings.MAX_DISTINCT_SENDERS, maxClamped.farewellSettings.requiredDistinctSenders)
            assertEquals(FarewellSettings.MAX_WINDOW_SECONDS, maxClamped.farewellSettings.windowSeconds)
        } finally {
            store.setGreetingSettings(GreetingSettings())
            store.setFarewellSettings(FarewellSettings())
        }
    }

    @Test
    fun `flags persist durably across simulated process restart and rejoin with same session key and date`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "stage1_durable_flags_restart_test.db"
        context.deleteDatabase(dbName)
        try {
            val originalSession = ClassSession(
                id = LmsCalendarParser.stableSessionIdFromHex(hexA),
                title = "ریاضی مهندسی",
                startTimeMillis = day1Start,
                endTimeMillis = day1Start + 90 * 60_000L,
                joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hexA",
                serverStatus = NodeRoomSessionState.LIVE_NOW
            )

            // Process 1: mark greeting & farewell sent durably and close DB completely
            val db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            val repo1 = LocalRepository(db1)
            repo1.saveSyncedSessions(listOf(originalSession))
            repo1.markGreetingSentDurable(originalSession, nowMillis = day1Start + 60_000L)
            repo1.markFarewellSentDurable(originalSession, nowMillis = day1Start + 80 * 60_000L)
            db1.close()

            // Process 2 (simulated restart + network drop + upgraded joinfast URL on same date)
            val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            try {
                val repo2 = LocalRepository(db2)
                val rejoinedWithJoinFast = originalSession.copy(
                    id = "rejoined_different_temp_id",
                    joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/${hexA.uppercase()}/777",
                    greetingSent = false,
                    closingSent = false
                )

                assertEquals(
                    SessionMessageFlagKey.buildKey(originalSession),
                    SessionMessageFlagKey.buildKey(rejoinedWithJoinFast)
                )

                val persistedFlags = repo2.getSessionMessageFlags(rejoinedWithJoinFast)
                assertTrue(persistedFlags.greetingSent)
                assertTrue(persistedFlags.farewellSent)

                // Engine seeded from persisted flags must block duplicate greeting & farewell
                val engine = MessageTriggerEngine(
                    classId = rejoinedWithJoinFast.id,
                    endTimeMillis = rejoinedWithJoinFast.endTimeMillis,
                    initialGreetingSent = persistedFlags.greetingSent,
                    initialClosingSent = persistedFlags.farewellSent
                )
                assertTrue(engine.onSessionConnected(greetingEnabled = true) is MessageDecision.DuplicateBlocked)
                assertTrue(engine.onClockTick(rejoinedWithJoinFast.endTimeMillis + 1_000L, greetingEnabled = true) is MessageDecision.DuplicateBlocked)

                // Even after clearing class_sessions and re-syncing, flags are restored automatically
                repo2.clearAllSessions()
                repo2.saveSyncedSessions(listOf(rejoinedWithJoinFast))
                val restored = repo2.getSessionById(rejoinedWithJoinFast.id)!!
                assertTrue(restored.greetingSent)
                assertTrue(restored.closingSent)
            } finally {
                db2.close()
            }
        } finally {
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `different session or different date is NOT blocked by an old flag`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(db)
            val classADay1 = ClassSession(
                id = LmsCalendarParser.stableSessionIdFromHex(hexA),
                title = "الگوریتم",
                startTimeMillis = day1Start,
                endTimeMillis = day1Start + 90 * 60_000L,
                joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexA/10"
            )
            val classADay2 = classADay1.copy(
                startTimeMillis = day2Start,
                endTimeMillis = day2Start + 90 * 60_000L,
                joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexA/11"
            )
            val classBDay1 = ClassSession(
                id = LmsCalendarParser.stableSessionIdFromHex(hexB),
                title = "پایگاه داده",
                startTimeMillis = day1Start,
                endTimeMillis = day1Start + 90 * 60_000L,
                joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexB/20"
            )

            assertNotEquals(
                SessionMessageFlagKey.buildKey(classADay1),
                SessionMessageFlagKey.buildKey(classADay2)
            )
            assertNotEquals(
                SessionMessageFlagKey.buildKey(classADay1),
                SessionMessageFlagKey.buildKey(classBDay1)
            )

            repo.markGreetingSentDurable(classADay1)
            repo.markFarewellSentDurable(classADay1)

            val flagsADay1 = repo.getSessionMessageFlags(classADay1)
            val flagsADay2 = repo.getSessionMessageFlags(classADay2)
            val flagsBDay1 = repo.getSessionMessageFlags(classBDay1)

            assertTrue(flagsADay1.greetingSent && flagsADay1.farewellSent)
            assertFalse(flagsADay2.greetingSent || flagsADay2.farewellSent)
            assertFalse(flagsBDay1.greetingSent || flagsBDay1.farewellSent)

            // Syncing fresh next-day & different-class sessions must NOT inherit old flags
            repo.saveSyncedSessions(listOf(classADay2, classBDay1))
            val saved = repo.getLiveSessions().associateBy { it.id }
            assertFalse(saved[classADay2.id]!!.greetingSent)
            assertFalse(saved[classADay2.id]!!.closingSent)
            assertFalse(saved[classBDay1.id]!!.greetingSent)
            assertFalse(saved[classBDay1.id]!!.closingSent)
        } finally {
            db.close()
        }
    }

    @Test
    fun `legacy markGreetingSent and markClosingSent mirror into durable table and MIGRATION_5_6 keeps rows`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(db)
            val session = ClassSession(
                id = LmsCalendarParser.stableSessionIdFromHex(hexA),
                title = "مدار منطقی",
                startTimeMillis = day1Start,
                endTimeMillis = day1Start + 90 * 60_000L,
                joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexA/5"
            )
            repo.saveSyncedSessions(listOf(session))
            repo.markGreetingSent(session.id)
            repo.markClosingSent(session.id)

            val flags = repo.getSessionMessageFlags(session)
            assertTrue(flags.greetingSent)
            assertTrue(flags.farewellSent)
        } finally {
            db.close()
        }

        // Verify MIGRATION_5_6 creates session_message_flags without losing class_sessions
        val dbName = "migration_test_v5_v6.db"
        context.deleteDatabase(dbName)
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS class_sessions (
                            id TEXT NOT NULL PRIMARY KEY,
                            title TEXT NOT NULL,
                            startTimeMillis INTEGER NOT NULL,
                            endTimeMillis INTEGER NOT NULL,
                            joinUrl TEXT NOT NULL,
                            sourceDateLabel TEXT NOT NULL,
                            status TEXT NOT NULL,
                            greetingSent INTEGER NOT NULL,
                            closingSent INTEGER NOT NULL,
                            isDryRun INTEGER NOT NULL,
                            autoJoinEnabled INTEGER NOT NULL DEFAULT 1,
                            serverStatus TEXT NOT NULL DEFAULT 'UNKNOWN',
                            userStatus TEXT NOT NULL DEFAULT 'IDLE',
                            endedByInstructor INTEGER NOT NULL DEFAULT 0,
                            isSupplementary INTEGER NOT NULL DEFAULT 0
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO class_sessions
                        (id, title, startTimeMillis, endTimeMillis, joinUrl, sourceDateLabel, status, greetingSent, closingSent, isDryRun, autoJoinEnabled, serverStatus, userStatus, endedByInstructor, isSupplementary)
                        VALUES ('legacy_1', 'درس قدیمی', $day1Start, ${day1Start + 3600_000L}, 'https://lms3.ui.ac.ir/jaam/joinfuture/$hexA', '06 دی 05', 'SCHEDULED', 1, 0, 0, 1, 'LIVE_NOW', 'IDLE', 0, 1)
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val rawDb = helper.writableDatabase
        try {
            AppDatabase.MIGRATION_5_6.migrate(rawDb)
            val c1 = rawDb.query("SELECT id, greetingSent, isSupplementary FROM class_sessions WHERE id = 'legacy_1'")
            assertTrue(c1.moveToFirst())
            assertEquals("legacy_1", c1.getString(0))
            assertEquals(1, c1.getInt(1))
            assertEquals(1, c1.getInt(2))
            c1.close()

            rawDb.execSQL(
                "INSERT INTO session_message_flags (flagKey, classKey, dateKey, greetingSent, farewellSent, updatedAtMillis) VALUES ('hex_$hexA|1405-10-06', 'hex_$hexA', '1405-10-06', 1, 1, $day1Start)"
            )
            val c2 = rawDb.query("SELECT greetingSent, farewellSent FROM session_message_flags WHERE flagKey = 'hex_$hexA|1405-10-06'")
            assertTrue(c2.moveToFirst())
            assertEquals(1, c2.getInt(0))
            assertEquals(1, c2.getInt(1))
            c2.close()
        } finally {
            rawDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
