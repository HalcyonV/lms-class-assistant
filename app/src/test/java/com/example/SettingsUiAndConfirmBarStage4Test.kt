package com.example

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.data.SettingsStore
import com.example.domain.AppSettings
import com.example.domain.ChatMessageMode
import com.example.domain.FarewellSettings
import com.example.domain.GreetingSettings
import com.example.domain.SchedulerSnapshot
import com.example.session.ChatConfirmationAction
import com.example.session.ChatMessageConfirmController
import com.example.session.ConfirmMessageKind
import com.example.session.PendingChatConfirmation
import com.example.session.QuickConfirmationBar
import com.example.ui.FarewellSettingsCard
import com.example.ui.GreetingSettingsCard
import com.example.ui.SettingsScreen
import com.example.ui.theme.UiLmsAssistantTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SettingsUiAndConfirmBarStage4Test {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `default farewell text is خسته نباشید and خداقوت is optional preset only`() = runTest {
        val defaults = FarewellSettings()
        assertEquals("خسته نباشید", defaults.messageText)
        assertTrue(FarewellSettings.FAREWELL_PRESETS.contains("خسته نباشید"))
        assertTrue(FarewellSettings.FAREWELL_PRESETS.contains("خداقوت"))
        assertEquals("خسته نباشید", FarewellSettings.FAREWELL_PRESETS.first())

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)
        try {
            // Fresh/blank falls back to «خسته نباشید»
            store.setFarewellMessageText("")
            assertEquals("خسته نباشید", store.getCurrent().farewellSettings.messageText)

            // Existing user-customized text (including «خداقوت» or custom message) is preserved
            store.setFarewellMessageText("خداقوت")
            assertEquals("خداقوت", store.getCurrent().farewellSettings.messageText)

            store.setFarewellMessageText("ممنون استاد عزیز، خسته نباشید")
            assertEquals("ممنون استاد عزیز، خسته نباشید", store.getCurrent().farewellSettings.messageText)

            // Changing mode or thresholds does NOT overwrite custom text
            store.setFarewellMode(ChatMessageMode.CONFIRM)
            store.setFarewellRequiredDistinctSenders(4)
            store.setFarewellWindowSeconds(90)
            val reloaded = store.getCurrent().farewellSettings
            assertEquals("ممنون استاد عزیز، خسته نباشید", reloaded.messageText)
            assertEquals(ChatMessageMode.CONFIRM, reloaded.mode)
            assertEquals(4, reloaded.requiredDistinctSenders)
            assertEquals(90, reloaded.windowSeconds)
        } finally {
            store.setFarewellSettings(FarewellSettings())
            store.setGreetingSettings(GreetingSettings())
        }
    }

    @Test
    fun `validation accepts Persian digits and rejects invalid inputs without crashing`() {
        assertNull(FarewellSettings.validateMessageText("خسته نباشید"))
        assertNotNull(FarewellSettings.validateMessageText("   "))
        assertNotNull(FarewellSettings.validateMessageText(""))

        assertEquals(5 to null, FarewellSettings.validateDistinctSenders("۵"))
        assertEquals(3 to null, FarewellSettings.validateDistinctSenders("3"))
        assertNotNull(FarewellSettings.validateDistinctSenders("").second)
        assertNotNull(FarewellSettings.validateDistinctSenders("0").second)
        assertNotNull(FarewellSettings.validateDistinctSenders("-2").second)
        assertNotNull(FarewellSettings.validateDistinctSenders("abc").second)
        assertNotNull(FarewellSettings.validateDistinctSenders("999").second)

        assertEquals(120 to null, FarewellSettings.validateWindowSeconds("۱۲۰"))
        assertEquals(60 to null, FarewellSettings.validateWindowSeconds("60"))
        assertNotNull(FarewellSettings.validateWindowSeconds("").second)
        assertNotNull(FarewellSettings.validateWindowSeconds("0").second)
        assertNotNull(FarewellSettings.validateWindowSeconds("-10").second)
        assertNotNull(FarewellSettings.validateWindowSeconds("xyz").second)
        assertNotNull(FarewellSettings.validateWindowSeconds("2").second)
        assertNotNull(FarewellSettings.validateWindowSeconds("9999").second)
    }

    @Test
    fun `settings page renders both greeting and farewell cards independently`() {
        val sampleSettings = AppSettings(
            greetingSettings = GreetingSettings(mode = ChatMessageMode.AUTO, messageText = "سلام استاد وقتتون بخیر"),
            farewellSettings = FarewellSettings(mode = ChatMessageMode.AUTO, messageText = "خسته نباشید", requiredDistinctSenders = 3, windowSeconds = 60)
        )

        composeTestRule.setContent {
            UiLmsAssistantTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    SettingsScreen(
                        settings = sampleSettings,
                        schedulerSnapshot = SchedulerSnapshot(
                            exactAlarmGranted = true,
                            fullScreenIntentGranted = true,
                            batteryUnrestricted = true,
                            notificationsGranted = true
                        ),
                        hasCredentials = false,
                        maskedUsername = null,
                        onOperationModeChange = {},
                        onGreetingChange = {},
                        onJoinAudioChange = {},
                        onOpenLogin = {},
                        onOpenWebViewLogin = {},
                        onLogoutClearAll = {},
                        onSaveQuickComments = {},
                        onResetQuickComments = {},
                        onRequestNotificationPermission = {},
                        onOpenExactAlarmSettings = {},
                        onOpenBatterySettings = {}
                    )
                }
            }
        }

        // Greeting card visible with 10-minute auto/confirm hint and default text
        composeTestRule.onNodeWithTag("greeting_settings_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("greeting_timing_hint").assertIsDisplayed()
        composeTestRule.onNodeWithTag("greeting_text_input").assertTextContains("سلام استاد وقتتون بخیر")
        composeTestRule.onNodeWithTag("greeting_mode_off").assertIsDisplayed()
        composeTestRule.onNodeWithTag("greeting_mode_confirm").assertIsDisplayed()
        composeTestRule.onNodeWithTag("greeting_mode_auto").assertIsDisplayed()

        // Scroll to ensure Farewell card is displayed in viewport
        composeTestRule.onNodeWithTag("settings_screen_list")
            .performScrollToNode(hasTestTag("farewell_settings_card"))
        composeTestRule.onNodeWithTag("farewell_settings_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("farewell_text_input").assertTextContains("خسته نباشید")
        composeTestRule.onNodeWithTag("farewell_preset_1").assertTextContains("خداقوت")
        composeTestRule.onNodeWithTag("farewell_count_input").assertIsDisplayed()
        composeTestRule.onNodeWithTag("farewell_window_input").assertIsDisplayed()
    }

    @Test
    fun `selecting خداقوت preset fills text and cards stay completely independent`() {
        var greeting by mutableStateOf(GreetingSettings())
        var farewell by mutableStateOf(FarewellSettings())

        composeTestRule.setContent {
            UiLmsAssistantTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        GreetingSettingsCard(
                            settings = greeting,
                            onModeChange = { greeting = greeting.copy(mode = it) },
                            onMessageSave = { greeting = greeting.copy(messageText = it) }
                        )
                        FarewellSettingsCard(
                            settings = farewell,
                            onModeChange = { farewell = farewell.copy(mode = it) },
                            onSettingsSave = { farewell = it }
                        )
                    }
                }
            }
        }

        // Toggle greeting to OFF -> farewell remains untouched
        composeTestRule.onNodeWithTag("greeting_mode_off").performScrollTo().performClick()
        assertEquals(ChatMessageMode.OFF, greeting.mode)
        assertEquals(ChatMessageMode.AUTO, farewell.mode)
        assertEquals("خسته نباشید", farewell.messageText)

        // Pick «خداقوت» preset on farewell card -> fills text & saves, greeting stays OFF
        composeTestRule.onNodeWithTag("farewell_preset_1").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals("خداقوت", farewell.messageText)
        assertEquals(ChatMessageMode.OFF, greeting.mode)
        composeTestRule.onNodeWithTag("farewell_text_input").performScrollTo().assertTextContains("خداقوت")

        // Edit farewell count & window with Persian digits and save
        composeTestRule.onNodeWithTag("farewell_count_input").performScrollTo().performTextClearance()
        composeTestRule.onNodeWithTag("farewell_count_input").performTextInput("۵")
        composeTestRule.onNodeWithTag("farewell_window_input").performScrollTo().performTextClearance()
        composeTestRule.onNodeWithTag("farewell_window_input").performTextInput("۹۰")
        composeTestRule.onNodeWithTag("farewell_save_button").performScrollTo().assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertEquals(5, farewell.requiredDistinctSenders)
        assertEquals(90, farewell.windowSeconds)
        assertEquals("خداقوت", farewell.messageText)
        assertEquals(ChatMessageMode.OFF, greeting.mode)

        // Invalid count disables save button and shows inline error without crashing
        composeTestRule.onNodeWithTag("farewell_count_input").performScrollTo().performTextClearance()
        composeTestRule.onNodeWithTag("farewell_count_input").performTextInput("0")
        composeTestRule.onNodeWithTag("farewell_count_error", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("farewell_save_button").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `confirmation controller handles send-once cancel-no-retrigger and safe no-autosend timer expiry`() {
        val controller = ChatMessageConfirmController(defaultCountdownSeconds = 5)

        // 1. Show greeting confirmation
        val shown = controller.request(
            kind = ConfirmMessageKind.GREETING,
            eventKey = "greeting|cls1",
            rawText = "سلام استاد وقتتون بخیر",
            reason = "ورود دیرهنگام",
            alreadySent = false,
            sessionClosed = false
        )
        assertTrue(shown is ChatConfirmationAction.Show)
        assertEquals(5, (shown as ChatConfirmationAction.Show).pending.remainingSeconds)

        // Repeated request for same event does not re-trigger/reset timer
        assertEquals(
            ChatConfirmationAction.Ignore,
            controller.request(ConfirmMessageKind.GREETING, "greeting|cls1", "سلام", "late", false, false)
        )

        // Send fires at most once (double-tap safe)
        val firstSend = controller.onSend(sessionClosed = false)
        val secondSend = controller.onSend(sessionClosed = false)
        assertTrue(firstSend is ChatConfirmationAction.SendOnce)
        assertEquals("سلام استاد وقتتون بخیر", (firstSend as ChatConfirmationAction.SendOnce).text)
        assertEquals(ChatConfirmationAction.Ignore, secondSend)

        // Already-sent kind cannot re-trigger
        assertEquals(
            ChatConfirmationAction.Ignore,
            controller.request(ConfirmMessageKind.GREETING, "greeting|cls1_again", "سلام", "late", false, false)
        )

        // 2. Farewell cancel dismisses without sending and suppresses repeated re-trigger for same event
        val fwShow = controller.request(
            kind = ConfirmMessageKind.FAREWELL,
            eventKey = "farewell|cls1|ev1",
            rawText = "خسته نباشید",
            reason = "۳ نفر در ۶۰ ثانیه",
            alreadySent = false,
            sessionClosed = false
        )
        assertTrue(fwShow is ChatConfirmationAction.Show)
        val cancelled = controller.onCancel()
        assertTrue(cancelled is ChatConfirmationAction.Dismissed)
        assertFalse((cancelled as ChatConfirmationAction.Dismissed).expired)
        assertNull(controller.pending)
        assertTrue(controller.isDismissed("farewell|cls1|ev1"))

        assertEquals(
            ChatConfirmationAction.Ignore,
            controller.request(ConfirmMessageKind.FAREWELL, "farewell|cls1|ev1", "خسته نباشید", "repeat", false, false)
        )

        // 3. Safe timer expiry: countdown to 0 dismisses with expired=true and NO auto-send
        val fw2 = controller.request(
            kind = ConfirmMessageKind.FAREWELL,
            eventKey = "farewell|cls1|ev2",
            rawText = "خسته نباشید",
            reason = "۳ نفر",
            alreadySent = false,
            sessionClosed = false,
            countdownSeconds = 3
        )
        assertTrue(fw2 is ChatConfirmationAction.Show)
        assertEquals(2, (controller.tickOneSecond(false) as ChatConfirmationAction.Show).pending.remainingSeconds)
        assertEquals(1, (controller.tickOneSecond(false) as ChatConfirmationAction.Show).pending.remainingSeconds)
        val expired = controller.tickOneSecond(false)
        assertTrue(expired is ChatConfirmationAction.Dismissed)
        assertTrue((expired as ChatConfirmationAction.Dismissed).expired)
        assertNull(controller.pending)
        // Expired event will not re-trigger repeatedly
        assertEquals(
            ChatConfirmationAction.Ignore,
            controller.request(ConfirmMessageKind.FAREWELL, "farewell|cls1|ev2", "خسته نباشید", "repeat", false, false)
        )
    }

    @Test
    fun `QuickConfirmationBar renders preview countdown and dispatches send and cancel`() {
        var sentCount = 0
        var cancelCount = 0
        val samplePending = PendingChatConfirmation(
            kind = ConfirmMessageKind.FAREWELL,
            eventKey = "farewell|ui_test",
            text = "خسته نباشید",
            reason = "تکمیل حد نصاب",
            durationSeconds = 20,
            remainingSeconds = 14
        )

        composeTestRule.setContent {
            UiLmsAssistantTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    QuickConfirmationBar(
                        pending = samplePending,
                        onSendClick = { sentCount++ },
                        onCancelClick = { cancelCount++ }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("quick_confirmation_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("quick_confirmation_preview").assertTextContains("خسته نباشید", substring = true)
        composeTestRule.onNodeWithTag("quick_confirmation_countdown").assertTextContains("۱۴ ثانیه")
        composeTestRule.onNodeWithTag("quick_confirmation_progress").assertIsDisplayed()
        composeTestRule.onNodeWithText("در پایان زمان ارسال نمی‌شود").assertIsDisplayed()

        composeTestRule.onNodeWithTag("quick_confirmation_send").performClick()
        composeTestRule.onNodeWithTag("quick_confirmation_cancel").performClick()
        assertEquals(1, sentCount)
        assertEquals(1, cancelCount)
    }
}
