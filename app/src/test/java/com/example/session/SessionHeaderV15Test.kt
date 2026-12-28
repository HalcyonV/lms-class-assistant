package com.example.session

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.ui.theme.UiLmsAssistantTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionHeaderV15Test {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun expandedByDefault_hidesFitSlideButton_andShowsStatusRowAndToggle() {
        var toggleClicks = 0
        composeRule.setContent {
            UiLmsAssistantTheme {
                SessionHeader(
                    classTitle = "مبانی مهندسی ژنتیک",
                    isManualMode = false,
                    progress = SessionUiProgress(
                        entryStatus = SessionStepStatus.DONE,
                        audioStatus = SessionStepStatus.DONE
                    ),
                    showAudioRetry = false,
                    onRetryAudio = {},
                    onStop = {},
                    showRoomActions = true,
                    onOpenChat = {},
                    onToggleCollapse = { toggleClicks++ }
                )
            }
        }

        composeRule.onNodeWithTag("session_step_status_row").assertIsDisplayed()
        composeRule.onNodeWithTag("fit_bbb_slide_button").assertDoesNotExist()
        composeRule.onNodeWithTag("session_header_toggle_button").assertIsDisplayed()
        composeRule.onNodeWithTag("open_bbb_chat_button").assertIsDisplayed()
        composeRule.onNodeWithTag("session_stop_button").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("باز کردن چت کلاس").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("جمع کردن نوار بالا").assertIsDisplayed()

        composeRule.onNodeWithTag("session_header_toggle_button").performClick()
        assertEquals(1, toggleClicks)
    }

    @Test
    fun collapsedState_hidesStatusRow_andKeepsStopChatAndToggleVisible() {
        composeRule.setContent {
            UiLmsAssistantTheme {
                SessionHeader(
                    classTitle = "مبانی مهندسی ژنتیک",
                    isManualMode = true,
                    progress = SessionUiProgress(
                        entryStatus = SessionStepStatus.DONE,
                        audioStatus = SessionStepStatus.DONE
                    ),
                    showAudioRetry = true,
                    onRetryAudio = {},
                    onStop = {},
                    showRoomActions = true,
                    onOpenChat = {},
                    isCollapsed = true,
                    isChatOpen = false
                )
            }
        }

        composeRule.onNodeWithTag("session_step_status_row").assertDoesNotExist()
        composeRule.onNodeWithTag("session_retry_audio_button").assertDoesNotExist()
        composeRule.onNodeWithTag("fit_bbb_slide_button").assertDoesNotExist()
        composeRule.onNodeWithTag("session_stop_button").assertIsDisplayed()
        composeRule.onNodeWithTag("open_bbb_chat_button").assertIsDisplayed()
        composeRule.onNodeWithTag("session_header_toggle_button").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("باز کردن نوار بالا").assertIsDisplayed()
    }

    @Test
    fun chatButton_updatesContentDescriptionWhenOpen_andInvokesCallback() {
        var chatClicks = 0
        composeRule.setContent {
            UiLmsAssistantTheme {
                SessionHeader(
                    classTitle = "کلاس تست",
                    isManualMode = false,
                    progress = SessionUiProgress(),
                    showAudioRetry = false,
                    onRetryAudio = {},
                    onStop = {},
                    showRoomActions = true,
                    onOpenChat = { chatClicks++ },
                    isChatOpen = true
                )
            }
        }

        composeRule.onNodeWithContentDescription("بستن گپ").assertIsDisplayed()
        composeRule.onNodeWithTag("open_bbb_chat_button").performClick()
        assertEquals(1, chatClicks)
    }

    @Test
    fun fitSlideButton_isDisplayedOnlyWhenExplicitlyEnabled() {
        var fitClicks = 0
        composeRule.setContent {
            UiLmsAssistantTheme {
                SessionHeader(
                    classTitle = "کلاس تست",
                    isManualMode = false,
                    progress = SessionUiProgress(),
                    showAudioRetry = false,
                    onRetryAudio = {},
                    onStop = {},
                    showRoomActions = true,
                    onFitSlide = { fitClicks++ },
                    showFitSlideButton = true
                )
            }
        }

        composeRule.onNodeWithTag("fit_bbb_slide_button").assertIsDisplayed()
        composeRule.onNodeWithTag("fit_bbb_slide_button").performClick()
        assertEquals(1, fitClicks)
    }
}
