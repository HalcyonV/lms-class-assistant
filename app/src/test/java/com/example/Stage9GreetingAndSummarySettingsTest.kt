package com.example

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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import com.example.domain.ChatMessageMode
import com.example.domain.FarewellSettings
import com.example.domain.GreetingSettings
import com.example.ui.FarewellSettingsCard
import com.example.ui.GreetingSettingsCard
import com.example.ui.theme.UiLmsAssistantTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage9GreetingAndSummarySettingsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    @Test
    fun `GreetingSettings slider snapping, presets without farewell phrase, and summaries are accurate`() {
        assertEquals(5, GreetingSettings.MIN_AUTO_WINDOW_MINUTES)
        assertEquals(30, GreetingSettings.MAX_SLIDER_AUTO_WINDOW_MINUTES)
        assertEquals(5, GreetingSettings.AUTO_WINDOW_STEP_MINUTES)
        assertEquals(10, GreetingSettings.DEFAULT_AUTO_WINDOW_MINUTES)

        assertEquals(5, GreetingSettings.snapAutoWindowMinutes(1))
        assertEquals(5, GreetingSettings.snapAutoWindowMinutes(5))
        assertEquals(10, GreetingSettings.snapAutoWindowMinutes(8))
        assertEquals(15, GreetingSettings.snapAutoWindowMinutes(13))
        assertEquals(20, GreetingSettings.snapAutoWindowMinutes(22))
        assertEquals(30, GreetingSettings.snapAutoWindowMinutes(28))
        assertEquals(30, GreetingSettings.snapAutoWindowMinutes(99))

        assertTrue(GreetingSettings.GREETING_PRESETS.isNotEmpty())
        assertTrue(GreetingSettings.GREETING_PRESETS.none { it.contains("خسته نباشید") })
        assertEquals(
            listOf(ChatMessageMode.CONFIRM, ChatMessageMode.OFF),
            GreetingSettings.LATE_MODE_OPTIONS
        )

        val autoConfirmSummary = GreetingSettings(
            mode = ChatMessageMode.AUTO,
            messageText = "سلام استاد",
            autoWindowMinutes = 15,
            lateMode = ChatMessageMode.CONFIRM
        ).summaryFa()
        assertTrue(autoConfirmSummary.contains("۱۵ دقیقه"))
        assertTrue(autoConfirmSummary.contains("سلام استاد"))
        assertTrue(autoConfirmSummary.contains("با تأیید"))

        val autoOffSummary = GreetingSettings(
            mode = ChatMessageMode.AUTO,
            messageText = "سلام استاد",
            autoWindowMinutes = 20,
            lateMode = ChatMessageMode.OFF
        ).summaryFa()
        assertTrue(autoOffSummary.contains("۲۰ دقیقه"))
        assertTrue(autoOffSummary.contains("ارسال نمی‌شود"))

        val confirmSummary = GreetingSettings(mode = ChatMessageMode.CONFIRM, messageText = "درود").summaryFa()
        assertTrue(confirmSummary.contains("تأیید گرفته می‌شود"))
        assertTrue(confirmSummary.contains("درود"))

        val offSummary = GreetingSettings(mode = ChatMessageMode.OFF).summaryFa()
        assertTrue(offSummary.contains("ارسال نمی‌شود"))

        val fwAuto = FarewellSettings(
            mode = ChatMessageMode.AUTO,
            messageText = "خداقوت",
            requiredDistinctSenders = 4,
            windowSeconds = 90
        ).summaryFa()
        assertTrue(fwAuto.contains("۴ نفر"))
        assertTrue(fwAuto.contains("۹۰ ثانیه"))
        assertTrue(fwAuto.contains("خداقوت"))
        assertTrue(fwAuto.contains("خودکار"))
    }

    @Test
    fun `GreetingSettingsCard shows slider and late mode only in AUTO, supports presets, summary, and reset`() {
        var settings by mutableStateOf(GreetingSettings())
        var lateModeSelected: ChatMessageMode? = null
        var savedPreset: String? = null
        var resetCalled = 0

        composeTestRule.setContent {
            UiLmsAssistantTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        GreetingSettingsCard(
                            settings = settings,
                            onModeChange = { mode -> settings = settings.copy(mode = mode) },
                            onMessageSave = { text ->
                                savedPreset = text
                                settings = settings.copy(messageText = text)
                            },
                            onAutoWindowMinutesChange = { m -> settings = settings.copy(autoWindowMinutes = m) },
                            onLateModeChange = { lm ->
                                lateModeSelected = lm
                                settings = settings.copy(lateMode = lm)
                            },
                            onResetDefaults = {
                                resetCalled++
                                settings = GreetingSettings()
                            }
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()
        // At defaults: reset disabled, slider & late options visible in AUTO mode
        composeTestRule.onNodeWithTag("greeting_reset_defaults_button").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("greeting_window_slider").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("greeting_late_mode_confirm").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("greeting_late_mode_off").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("greeting_live_summary").performScrollTo().assertTextContains("۱۰ دقیقه", substring = true)

        // Switch late mode to OFF (ارسال نشود)
        composeTestRule.onNodeWithTag("greeting_late_mode_off").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(ChatMessageMode.OFF, lateModeSelected)
        composeTestRule.onNodeWithTag("greeting_live_summary").performScrollTo().assertTextContains("ارسال نمی‌شود", substring = true)
        composeTestRule.onNodeWithTag("greeting_reset_defaults_button").performScrollTo().assertIsEnabled()

        // Tap a greeting preset chip
        composeTestRule.onNodeWithTag("greeting_preset_1").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(GreetingSettings.GREETING_PRESETS[1], savedPreset)
        assertFalse(savedPreset.orEmpty().contains("خسته نباشید"))

        // Switch to CONFIRM -> slider & late mode hidden
        composeTestRule.onNodeWithTag("greeting_mode_confirm").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("greeting_window_slider").assertDoesNotExist()
        composeTestRule.onNodeWithTag("greeting_late_mode_confirm").assertDoesNotExist()
        composeTestRule.onNodeWithTag("greeting_late_mode_off").assertDoesNotExist()

        // Switch to OFF -> slider & late mode still hidden
        composeTestRule.onNodeWithTag("greeting_mode_off").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("greeting_window_slider").assertDoesNotExist()

        // Reset restores defaults cleanly
        composeTestRule.onNodeWithTag("greeting_reset_defaults_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, resetCalled)
        assertEquals(GreetingSettings(), settings)
        composeTestRule.onNodeWithTag("greeting_window_slider").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("greeting_reset_defaults_button").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `FarewellSettingsCard shows live summary and resets cleanly to defaults`() {
        var settings by mutableStateOf(
            FarewellSettings(
                mode = ChatMessageMode.CONFIRM,
                messageText = "خداقوت",
                requiredDistinctSenders = 5,
                windowSeconds = 120
            )
        )
        var resetCalled = 0

        composeTestRule.setContent {
            UiLmsAssistantTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        FarewellSettingsCard(
                            settings = settings,
                            onModeChange = { mode -> settings = settings.copy(mode = mode) },
                            onSettingsSave = { updated -> settings = updated },
                            onResetDefaults = {
                                resetCalled++
                                settings = FarewellSettings()
                            }
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("farewell_live_summary").performScrollTo()
            .assertTextContains("۵ نفر", substring = true)
            .assertTextContains("۱۲۰ ثانیه", substring = true)
            .assertTextContains("خداقوت", substring = true)
        composeTestRule.onNodeWithTag("farewell_reset_defaults_button").performScrollTo().assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertEquals(1, resetCalled)
        assertEquals(FarewellSettings(), settings)
        composeTestRule.onNodeWithTag("farewell_live_summary").performScrollTo()
            .assertTextContains("۳ نفر", substring = true)
            .assertTextContains("۶۰ ثانیه", substring = true)
            .assertTextContains("خسته نباشید", substring = true)
        composeTestRule.onNodeWithTag("farewell_reset_defaults_button").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `MainViewModel, MainActivity, SettingsScreen, and Slider onValueChangeFinished are wired`() {
        val cardsSrc = resolveProjectFile("app/src/main/java/com/example/ui/ChatMessageSettingsCards.kt").readText()
        assertTrue(cardsSrc.contains("onValueChangeFinished = {"))
        assertTrue(cardsSrc.contains("onAutoWindowMinutesChange(sliderMinutes)"))
        assertTrue(cardsSrc.contains("if (settings.mode == ChatMessageMode.AUTO)"))
        assertTrue(cardsSrc.contains("GreetingSettings.GREETING_PRESETS"))
        assertTrue(cardsSrc.contains("greeting_reset_defaults_button"))
        assertTrue(cardsSrc.contains("farewell_reset_defaults_button"))

        val vmSrc = resolveProjectFile("app/src/main/java/com/example/ui/MainViewModel.kt").readText()
        assertTrue(vmSrc.contains("fun setGreetingAutoWindowMinutes("))
        assertTrue(vmSrc.contains("fun setGreetingLateMode("))
        assertTrue(vmSrc.contains("fun resetGreetingSettings("))
        assertTrue(vmSrc.contains("fun resetFarewellSettings("))

        val activitySrc = resolveProjectFile("app/src/main/java/com/example/MainActivity.kt").readText()
        assertTrue(activitySrc.contains("onGreetingAutoWindowChange = viewModel::setGreetingAutoWindowMinutes"))
        assertTrue(activitySrc.contains("onGreetingLateModeChange = viewModel::setGreetingLateMode"))
        assertTrue(activitySrc.contains("onGreetingResetDefaults = viewModel::resetGreetingSettings"))
        assertTrue(activitySrc.contains("onFarewellResetDefaults = viewModel::resetFarewellSettings"))
    }
}
