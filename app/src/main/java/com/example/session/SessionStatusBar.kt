package com.example.session

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.ui.theme.SuccessContainer
import com.example.ui.theme.SuccessGreen

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionHeader(
    classTitle: String,
    isManualMode: Boolean,
    progress: SessionUiProgress,
    showAudioRetry: Boolean,
    onRetryAudio: () -> Unit,
    onStop: () -> Unit,
    showRoomActions: Boolean = false,
    onOpenChat: () -> Unit = {},
    onFitSlide: () -> Unit = {},
    isCollapsed: Boolean = false,
    onToggleCollapse: () -> Unit = {},
    showFitSlideButton: Boolean = false,
    isChatOpen: Boolean = false
) {
    val statusDotColor = when {
        progress.entryStatus == SessionStepStatus.FAILED ||
            progress.audioStatus == SessionStepStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
        progress.entryStatus == SessionStepStatus.DONE &&
            (progress.audioStatus == SessionStepStatus.DONE || progress.audioStatus == SessionStepStatus.DISABLED) -> SuccessGreen
        else -> MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.7f)
    }

    Surface(
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        tonalElevation = 4.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .statusBarsPadding()
                .padding(
                    horizontal = if (isCollapsed) 10.dp else 12.dp,
                    vertical = if (isCollapsed) 4.dp else 6.dp
                ),
            verticalArrangement = Arrangement.spacedBy(if (isCollapsed) 0.dp else 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isCollapsed) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusDotColor)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = classTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isManualMode && !isCollapsed) {
                            Text(
                                text = "حالت دستی • پیام خودکار",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (showRoomActions) {
                    IconButton(
                        onClick = onOpenChat,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("open_bbb_chat_button")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isChatOpen) {
                                        MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.22f)
                                    } else {
                                        Color.Transparent
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Chat,
                                contentDescription = if (isChatOpen) "بستن گپ" else "باز کردن چت کلاس",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                IconButton(
                    onClick = onToggleCollapse,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("session_header_toggle_button")
                ) {
                    Icon(
                        imageVector = if (isCollapsed) {
                            Icons.Filled.KeyboardArrowDown
                        } else {
                            Icons.Filled.KeyboardArrowUp
                        },
                        contentDescription = if (isCollapsed) "باز کردن نوار بالا" else "جمع کردن نوار بالا",
                        tint = MaterialTheme.colorScheme.onPrimary
                    )
                }

                Button(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = if (isCollapsed) {
                        PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    } else {
                        PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    },
                    modifier = Modifier.testTag("session_stop_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Stop,
                        contentDescription = "توقف جلسه",
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "توقف",
                        maxLines = 1,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }

            AnimatedVisibility(visible = !isCollapsed) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Locked hardware safety indicators
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LockedSafetyChip(Icons.Filled.MicOff, "میکروفون خاموش")
                        LockedSafetyChip(Icons.Filled.VideocamOff, "دوربین خاموش")
                    }

                    // Step-by-step live status with clear checkmarks
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.testTag("session_step_status_row")
                    ) {
                        StepStatusBadge(
                            label = progress.entryLabel,
                            status = progress.entryStatus,
                            testTag = "step_entry_badge"
                        )
                        StepStatusBadge(
                            label = progress.audioLabel,
                            status = progress.audioStatus,
                            testTag = "step_audio_badge"
                        )
                        StepStatusBadge(
                            label = progress.greetingLabel,
                            status = progress.greetingStatus,
                            testTag = "step_greeting_badge"
                        )
                        if (progress.closingLabel.isNotBlank()) {
                            StepStatusBadge(
                                label = progress.closingLabel,
                                status = progress.closingStatus,
                                testTag = "step_closing_badge"
                            )
                        }
                    }

                    if (showAudioRetry || (showRoomActions && showFitSlideButton)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (showRoomActions && showFitSlideButton) {
                                OutlinedButton(
                                    onClick = onFitSlide,
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.14f),
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    ),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("fit_bbb_slide_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.FitScreen,
                                        contentDescription = "تنظیم اسلاید با صفحه",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("تنظیم اسلاید")
                                }
                            }
                            if (showAudioRetry) {
                                OutlinedButton(
                                    onClick = onRetryAudio,
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.14f),
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    ),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("session_retry_audio_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("تلاش مجدد صوت")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LockedSafetyChip(icon: ImageVector, label: String) {
    Row(
        modifier = Modifier
            .background(
                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.14f),
                shape = RoundedCornerShape(99.dp)
            )
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            modifier = Modifier.size(13.dp),
            tint = MaterialTheme.colorScheme.onPrimary
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimary,
            maxLines = 1
        )
    }
}

@Composable
private fun StepStatusBadge(
    label: String,
    status: SessionStepStatus,
    testTag: String
) {
    val bg: Color
    val fg: Color
    when (status) {
        SessionStepStatus.DONE -> {
            bg = SuccessContainer
            fg = SuccessGreen
        }
        SessionStepStatus.FAILED -> {
            bg = MaterialTheme.colorScheme.errorContainer
            fg = MaterialTheme.colorScheme.onErrorContainer
        }
        SessionStepStatus.IN_PROGRESS -> {
            bg = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.92f)
            fg = MaterialTheme.colorScheme.primary
        }
        SessionStepStatus.PENDING, SessionStepStatus.DISABLED -> {
            bg = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.16f)
            fg = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f)
        }
    }

    Row(
        modifier = Modifier
            .background(bg, RoundedCornerShape(99.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        when (status) {
            SessionStepStatus.DONE -> Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = "انجام شد",
                modifier = Modifier.size(14.dp),
                tint = fg
            )
            SessionStepStatus.FAILED -> Icon(
                imageVector = Icons.Filled.ErrorOutline,
                contentDescription = "خطا",
                modifier = Modifier.size(14.dp),
                tint = fg
            )
            SessionStepStatus.IN_PROGRESS -> CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                strokeWidth = 2.dp,
                color = fg
            )
            SessionStepStatus.PENDING, SessionStepStatus.DISABLED -> Icon(
                imageVector = Icons.Filled.Schedule,
                contentDescription = "در نوبت",
                modifier = Modifier.size(13.dp),
                tint = fg
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (status == SessionStepStatus.DONE || status == SessionStepStatus.FAILED) {
                FontWeight.Bold
            } else {
                FontWeight.Medium
            },
            color = fg,
            maxLines = 1
        )
    }
}

@Composable
fun SessionLoadingOverlay(
    stageTitle: String,
    detailText: String
) {
    Surface(
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.96f),
        modifier = Modifier
            .fillMaxSize()
            .testTag("session_loading_overlay")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(40.dp),
                strokeWidth = 3.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stageTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )
            if (detailText.isNotBlank()) {
                Text(
                    text = detailText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
fun SessionTopLoadingBar(
    stageTitle: String,
    detailText: String
) {
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("session_top_loading_bar")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stageTitle,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (detailText.isNotBlank()) {
                    Text(
                        text = detailText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
fun SessionErrorOverlay(
    errorStep: String?,
    errorMessage: String,
    currentUrl: String,
    onRetry: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp)
            .testTag("session_error_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.ErrorOutline,
                contentDescription = "خطا",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(40.dp)
            )
            if (!errorStep.isNullOrBlank()) {
                Text(
                    text = errorStep,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
            }
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )
            if (currentUrl.isNotBlank()) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = currentUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
            Button(
                onClick = onRetry,
                modifier = Modifier.testTag("session_retry_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("تلاش مجدد")
            }
        }
    }
}

@Composable
fun SessionCompletedOverlay(
    reasonText: String,
    titleText: String = "کلاس به پایان رسید",
    subtitleText: String = "در حال بستن صفحه جلسه...",
    onRetry: (() -> Unit)? = null
) {
    val accentColor = if (onRetry != null) {
        MaterialTheme.colorScheme.primary
    } else {
        SuccessGreen
    }
    val backdropColor = if (onRetry != null) {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    } else {
        SuccessContainer.copy(alpha = 0.45f)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backdropColor)
            .padding(24.dp)
            .testTag("session_completed_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 4.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = if (onRetry != null) Icons.Filled.Info else Icons.Filled.CheckCircle,
                    contentDescription = titleText,
                    tint = accentColor,
                    modifier = Modifier.size(48.dp)
                )
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = accentColor,
                    textAlign = TextAlign.Center
                )
                if (reasonText.isNotBlank()) {
                    Text(
                        text = reasonText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                }
                if (subtitleText.isNotBlank()) {
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
                if (onRetry != null) {
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = onRetry,
                        modifier = Modifier.testTag("session_retry_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("تلاش مجدد")
                    }
                }
            }
        }
    }
}

@Composable
fun SessionQuickCommentsBar(
    comments: List<String>,
    chipStatuses: Map<Int, QuickChipStatus>,
    feedbackText: String?,
    feedbackIsError: Boolean,
    onChipClick: (index: Int, comment: String) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .testTag("session_quick_comments_bar")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "ارسال سریع",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!feedbackText.isNullOrBlank()) {
                    Text(
                        text = feedbackText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (feedbackIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            SuccessGreen
                        },
                        modifier = Modifier.testTag("quick_comment_feedback")
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                comments.forEachIndexed { idx, comment ->
                    val status = chipStatuses[idx] ?: QuickChipStatus.IDLE
                    val colors = when (status) {
                        QuickChipStatus.SENT -> AssistChipDefaults.assistChipColors(
                            containerColor = SuccessContainer,
                            labelColor = SuccessGreen,
                            leadingIconContentColor = SuccessGreen
                        )
                        QuickChipStatus.FAILED -> AssistChipDefaults.assistChipColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            labelColor = MaterialTheme.colorScheme.onErrorContainer,
                            leadingIconContentColor = MaterialTheme.colorScheme.onErrorContainer
                        )
                        else -> AssistChipDefaults.assistChipColors()
                    }
                    AssistChip(
                        onClick = { onChipClick(idx, comment) },
                        enabled = status != QuickChipStatus.SENDING,
                        colors = colors,
                        leadingIcon = {
                            when (status) {
                                QuickChipStatus.SENDING -> CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                                QuickChipStatus.SENT -> Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = "ارسال شد",
                                    modifier = Modifier.size(16.dp)
                                )
                                QuickChipStatus.FAILED -> Icon(
                                    imageVector = Icons.Filled.ErrorOutline,
                                    contentDescription = "ارسال نشد",
                                    modifier = Modifier.size(16.dp)
                                )
                                QuickChipStatus.IDLE -> Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        },
                        label = { Text(comment) },
                        modifier = Modifier.testTag("quick_comment_chip_$idx")
                    )
                }
            }
        }
    }
}
