package com.example

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.example.data.SettingsStore
import com.example.data.settingsDataStore
import com.example.domain.ChatMessageMode
import com.example.domain.ChatTimePolicy
import com.example.domain.ClassSession
import com.example.domain.FarewellChatCounter
import com.example.domain.FarewellSettings
import com.example.domain.FarewellTriggerDecision
import com.example.domain.GreetingSettings
import com.example.domain.PersianTextUtils
import com.example.domain.ServerClock
import com.example.domain.TimeAwareChatAction
import com.example.session.ChatConfirmationAction
import com.example.session.ChatMessageConfirmController
import com.example.session.ConfirmMessageKind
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
class DomainLogicFixStage2Test {

    private val min = 60_000L
    private val start = 1_766_800_000_000L
    private val end90 = start + 90 * min

    private val baseSession = ClassSession(
        id = "stage2_cls_1",
        title = "ساختمان داده",
        startTimeMillis = start,
        endTimeMillis = end90,
        joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/1111111111111111"
    )

    private fun syncedClockAt(serverNowMillis: Long): ServerClock {
        return ServerClock(deviceClock = { serverNowMillis }).apply {
            restoreOffset(0L, markSynced = true)
        }
    }

    @Test
    fun `ChatTimePolicy checks isSynced before any time comparison and never auto-sends unsynced`() {
        val settings = GreetingSettings(mode = ChatMessageMode.AUTO)

        // Far before windowStart on unsynced clock: must NOT suppress via untrusted clock
        val unsyncedEarly = ServerClock(deviceClock = { start - 120 * min })
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, unsyncedEarly)
                is TimeAwareChatAction.RequestConfirmation
        )

        // Far after windowEnd on unsynced clock: must NOT suppress via untrusted clock
        val unsyncedLate = ServerClock(deviceClock = { end90 + 120 * min })
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, unsyncedLate)
                is TimeAwareChatAction.RequestConfirmation
        )

        // Inside first 10 minutes on unsynced clock: must NEVER auto-send
        val unsyncedInside = ServerClock(deviceClock = { start + 2 * min })
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, unsyncedInside)
                is TimeAwareChatAction.RequestConfirmation
        )

        // OFF and alreadySent still take precedence even when unsynced
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, GreetingSettings(mode = ChatMessageMode.OFF), unsyncedInside)
                is TimeAwareChatAction.Suppressed
        )
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, unsyncedInside, alreadySent = true)
                is TimeAwareChatAction.DuplicateBlocked
        )

        // Once synced, time window checks behave normally
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, syncedClockAt(start - 120 * min))
                is TimeAwareChatAction.Suppressed
        )
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, syncedClockAt(end90 + 120 * min))
                is TimeAwareChatAction.Suppressed
        )
        assertTrue(
            ChatTimePolicy.evaluateGreeting(baseSession, settings, syncedClockAt(start + 2 * min))
                is TimeAwareChatAction.AutoSend
        )
    }

    @Test
    fun `PersianTextUtils strips Bidi controls and emoji from word counts and keyword matching`() {
        // Bidi markers must not split words or inflate count
        assertEquals("خداقوت", PersianTextUtils.normalizePersianForMatch("خدا\u200Fقوت"))
        assertEquals(1, PersianTextUtils.countWordsForMatch("\u2066خدا\u200Eقوت\u2069"))
        assertEquals("خسته نباشید", PersianTextUtils.normalizePersianForMatch("\u202Aخسته \u200F نباشید\u202C\u061C\uFEFF"))
        assertEquals(2, PersianTextUtils.countWordsForMatch("\u202Aخسته \u200F نباشید\u202C\u061C\uFEFF"))

        // Emoji (surrogate pairs, skin tone, variation selectors, ZWJ, dingbats) must not inflate count
        val emojiHeavy = "سلام استاد خسته نباشید \uD83D\uDE4F\uD83C\uDFFB \uD83D\uDC4F \uD83C\uDF39 ❤️ ✨ \uD83C\uDF93"
        assertEquals(4, PersianTextUtils.countWordsForMatch(emojiHeavy))
        assertEquals("سلام استاد خسته نباشید", PersianTextUtils.normalizePersianForMatch(emojiHeavy))

        // Emoji fused between words still allows matching
        assertEquals("ممنون استاد", PersianTextUtils.normalizePersianForMatch("ممنون\uD83D\uDE4Fاستاد"))
        assertEquals(2, PersianTextUtils.countWordsForMatch("ممنون\uD83D\uDE4Fاستاد"))

        // Emoji-only and Bidi-only count as 0 words
        assertEquals(0, PersianTextUtils.countWordsForMatch("\u200F\u2066\uD83D\uDE4F\uD83C\uDFFB ❤️ \uD83D\uDC68\u200D\uD83C\uDF93\u2069"))

        // FarewellChatCounter matches emoji-heavy message that would previously exceed 6 words
        val matched = FarewellChatCounter.findMatchingKeyword(
            "خسته نباشید استاد \uD83D\uDE4F \uD83D\uDC4F \uD83C\uDF39 \uD83C\uDF93 \uD83D\uDE0A ❤️"
        )
        assertEquals("خسته نباشید", matched)

        // Bidi-wrapped keyword still counts in FarewellChatCounter
        val counter = FarewellChatCounter(initialJoinedAtMillis = start)
        val settings = FarewellSettings(mode = ChatMessageMode.AUTO, requiredDistinctSenders = 2, windowSeconds = 60)
        val d1 = counter.onChatMessageReceived(
            "m1", "u1", "علی", "\u2066خدا\u200Fقوت\u2069 \uD83D\uDE4F\uD83C\uDFFB",
            start + 1_000L, isSelf = false, isInstructor = false, settings = settings
        )
        val d2 = counter.onChatMessageReceived(
            "m2", "u2", "سارا", "خسته نباشید استاد \uD83D\uDC4F \uD83C\uDF39 ❤️ \uD83D\uDE4F \uD83C\uDF93",
            start + 2_000L, isSelf = false, isInstructor = false, settings = settings
        )
        assertTrue(d1 is FarewellTriggerDecision.Counted)
        assertTrue(d2 is FarewellTriggerDecision.Send)
    }

    @Test
    fun `farewell confirmation is queued while greeting bar is open and promotes cleanly on send cancel or expiry`() {
        // 1) Resolve greeting via Send -> queued farewell promotes immediately
        val c1 = ChatMessageConfirmController(defaultCountdownSeconds = 5)
        val gShow = c1.request(ConfirmMessageKind.GREETING, "g1", "سلام", "دیرتر", false, false, 5)
        assertTrue(gShow is ChatConfirmationAction.Show)
        val fwQueued = c1.request(ConfirmMessageKind.FAREWELL, "f1", "خسته نباشید", "۳ نفر", false, false, 10)
        assertTrue(fwQueued is ChatConfirmationAction.Queued)
        assertEquals(ConfirmMessageKind.GREETING, c1.pending?.kind)
        assertTrue(c1.hasQueued())

        // Duplicate farewell request while queued is ignored (no duplicate entries)
        val fwDup = c1.request(ConfirmMessageKind.FAREWELL, "f1", "خسته نباشید", "۴ نفر", false, false, 10)
        assertEquals(ChatConfirmationAction.Ignore, fwDup)
        assertEquals(1, c1.queuedItems().size)

        val gSent = c1.onSend(sessionClosed = false)
        assertTrue(gSent is ChatConfirmationAction.SendOnce)
        assertEquals(ConfirmMessageKind.FAREWELL, c1.pending?.kind)
        assertFalse(c1.hasQueued())

        // 2) Resolve greeting via Cancel -> queued farewell promotes immediately
        val c2 = ChatMessageConfirmController(defaultCountdownSeconds = 5)
        c2.request(ConfirmMessageKind.GREETING, "g2", "سلام", "دیرتر", false, false, 5)
        c2.request(ConfirmMessageKind.FAREWELL, "f2", "خداقوت", "۳ نفر", false, false, 10)
        val gCancelled = c2.onCancel()
        assertTrue(gCancelled is ChatConfirmationAction.Dismissed)
        assertEquals(ConfirmMessageKind.FAREWELL, c2.pending?.kind)

        // 3) Resolve greeting via Expiry -> queued farewell promotes immediately (no auto-send of greeting)
        val c3 = ChatMessageConfirmController(defaultCountdownSeconds = 3)
        c3.request(ConfirmMessageKind.GREETING, "g3", "سلام", "دیرتر", false, false, 3)
        c3.request(ConfirmMessageKind.FAREWELL, "f3", "خسته نباشید", "۳ نفر", false, false, 10)
        c3.tickOneSecond(false)
        c3.tickOneSecond(false)
        val gExpired = c3.tickOneSecond(false)
        assertTrue(gExpired is ChatConfirmationAction.Dismissed && gExpired.expired)
        assertEquals(ConfirmMessageKind.FAREWELL, c3.pending?.kind)

        // 4) Session closure clears both active and queued confirmations
        c3.request(ConfirmMessageKind.GREETING, "g4", "سلام", "دیرتر", false, false, 5)
        assertNotNull(c3.pending)
        c3.onSessionClosed()
        assertNull(c3.pending)
        assertFalse(c3.hasQueued())
    }

    @Test
    fun `farewell counter keeps counting while confirmation is pending and recovers without deadlock`() {
        val counter = FarewellChatCounter(initialJoinedAtMillis = start)
        val settings = FarewellSettings(mode = ChatMessageMode.CONFIRM, requiredDistinctSenders = 3, windowSeconds = 60)

        counter.onChatMessageReceived("m1", "u1", "علی", "خسته نباشید", start + 1_000L, false, false, settings = settings)
        counter.onChatMessageReceived("m2", "u2", "سارا", "خداقوت", start + 2_000L, false, false, settings = settings)
        val trigger = counter.onChatMessageReceived("m3", "u3", "مهدی", "ممنون استاد", start + 3_000L, false, false, settings = settings)
        assertTrue(trigger is FarewellTriggerDecision.NeedsConfirmation)
        assertTrue(counter.isConfirmationPending())

        // 4th distinct sender arrives while greeting bar is open / farewell confirmation is queued:
        // counter MUST keep counting visibly instead of returning Ignored or locking up
        val fourth = counter.onChatMessageReceived("m4", "u4", "رضا", "خسته نباشید", start + 4_000L, false, false, settings = settings)
        assertTrue(fourth is FarewellTriggerDecision.Counted)
        assertEquals(4, (fourth as FarewellTriggerDecision.Counted).distinctSenderCount)
        assertEquals(4, counter.currentDistinctCount(start + 5_000L, settings.windowMillis))

        // If deferred, pending flag clears cleanly and next qualifying message can re-trigger
        counter.onConfirmationDeferred()
        assertFalse(counter.isConfirmationPending())
        val retrigger = counter.onChatMessageReceived("m5", "u5", "مینا", "خداقوت", start + 6_000L, false, false, settings = settings)
        assertTrue(retrigger is FarewellTriggerDecision.NeedsConfirmation)
        assertEquals(5, (retrigger as FarewellTriggerDecision.NeedsConfirmation).distinctSenderCount)
    }

    @Test
    fun `SettingsStore derives farewell fallback from legacy setting when new keys absent without overwriting existing values`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)

        val legacyGreetingKey = booleanPreferencesKey("greeting_enabled")
        val farewellModeKey = stringPreferencesKey("farewell_mode")
        val farewellTextKey = stringPreferencesKey("farewell_message_text")

        // Pure helper checks
        val offFallback = store.resolveFarewellSettings(null, null, null, null, legacyGreetingEnabled = false)
        assertEquals(ChatMessageMode.OFF, offFallback.mode)
        val autoFallback = store.resolveFarewellSettings(null, null, null, null, legacyGreetingEnabled = true)
        assertEquals(ChatMessageMode.AUTO, autoFallback.mode)
        val preserved = store.resolveFarewellSettings("CONFIRM", "خداقوت", 4, 90, legacyGreetingEnabled = false)
        assertEquals(ChatMessageMode.CONFIRM, preserved.mode)
        assertEquals("خداقوت", preserved.messageText)
        assertEquals(4, preserved.requiredDistinctSenders)
        assertEquals(90, preserved.windowSeconds)

        try {
            // Real DataStore upgrade: legacy greeting_enabled=false and NO farewell_* keys -> farewell falls back to OFF
            context.settingsDataStore.edit { prefs ->
                prefs.clear()
                prefs[legacyGreetingKey] = false
            }
            val migratedOff = store.getCurrent()
            assertEquals(ChatMessageMode.OFF, migratedOff.farewellSettings.mode)

            // Real DataStore upgrade: legacy greeting_enabled=true and NO farewell_* keys -> farewell falls back to AUTO
            context.settingsDataStore.edit { prefs ->
                prefs.clear()
                prefs[legacyGreetingKey] = true
            }
            val migratedAuto = store.getCurrent()
            assertEquals(ChatMessageMode.AUTO, migratedAuto.farewellSettings.mode)

            // Existing new farewell_mode=CONFIRM must NOT be overwritten when legacy greeting_enabled=false
            context.settingsDataStore.edit { prefs ->
                prefs[legacyGreetingKey] = false
                prefs[farewellModeKey] = ChatMessageMode.CONFIRM.name
                prefs[farewellTextKey] = "خداقوت"
            }
            val preservedPrefs = store.getCurrent()
            assertEquals(ChatMessageMode.CONFIRM, preservedPrefs.farewellSettings.mode)
            assertEquals("خداقوت", preservedPrefs.farewellSettings.messageText)
        } finally {
            store.setGreetingSettings(GreetingSettings())
            store.setFarewellSettings(FarewellSettings())
        }
    }
}
