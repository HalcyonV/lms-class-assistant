package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.WavingHand
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.ChatMessageMode
import com.example.domain.FarewellSettings
import com.example.domain.GreetingSettings

/**
 * Independent settings card for the greeting (سلام) message.
 * Changing anything here only invokes [onModeChange] or [onMessageSave] and never alters farewell settings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GreetingSettingsCard(
    settings: GreetingSettings,
    onModeChange: (ChatMessageMode) -> Unit,
    onMessageSave: (String) -> Unit,
    modifier: Modifier = Modifier,
    onAutoWindowMinutesChange: (Int) -> Unit = {},
    onLateModeChange: (ChatMessageMode) -> Unit = {},
    onResetDefaults: () -> Unit = {}
) {
    var draftText by rememberSaveable { mutableStateOf(settings.messageText) }
    var textError by remember { mutableStateOf<String?>(null) }
    var sliderMinutes by rememberSaveable {
        mutableIntStateOf(GreetingSettings.snapAutoWindowMinutes(settings.autoWindowMinutes))
    }

    LaunchedEffect(settings.messageText) {
        draftText = settings.messageText
        textError = null
    }
    LaunchedEffect(settings.autoWindowMinutes) {
        sliderMinutes = GreetingSettings.snapAutoWindowMinutes(settings.autoWindowMinutes)
    }

    val isDirty = draftText.trim() != settings.messageText.trim()
    val liveSummary = settings.copy(
        messageText = draftText.trim().ifEmpty { GreetingSettings.DEFAULT_GREETING_TEXT },
        autoWindowMinutes = sliderMinutes
    ).summaryFa()
    val isDefault = settings == GreetingSettings() && !isDirty &&
        sliderMinutes == GreetingSettings.DEFAULT_AUTO_WINDOW_MINUTES

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("greeting_settings_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.WavingHand,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(7.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "پیام سلام",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "ارسال در ابتدای ورود به کلاس",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(
                    onClick = {
                        val defaults = GreetingSettings()
                        draftText = defaults.messageText
                        sliderMinutes = defaults.autoWindowMinutes
                        textError = null
                        onResetDefaults()
                    },
                    enabled = !isDefault,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("greeting_reset_defaults_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.RestartAlt,
                        contentDescription = "بازگشت به پیش‌فرض سلام",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("پیش‌فرض", style = MaterialTheme.typography.labelSmall)
                }
            }

            ChatModeSelectorRow(
                selectedMode = settings.mode,
                onSelectMode = onModeChange,
                tagPrefix = "greeting_mode"
            )

            if (settings.mode == ChatMessageMode.AUTO) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "بازه ارسال خودکار سلام",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "$sliderMinutes دقیقه اول",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("greeting_window_value_label")
                        )
                    }
                    Slider(
                        value = sliderMinutes.toFloat(),
                        onValueChange = { raw ->
                            sliderMinutes = GreetingSettings.snapAutoWindowMinutes(raw.roundToInt())
                        },
                        valueRange = GreetingSettings.MIN_AUTO_WINDOW_MINUTES.toFloat()..
                            GreetingSettings.MAX_SLIDER_AUTO_WINDOW_MINUTES.toFloat(),
                        steps = ((GreetingSettings.MAX_SLIDER_AUTO_WINDOW_MINUTES -
                            GreetingSettings.MIN_AUTO_WINDOW_MINUTES) /
                            GreetingSettings.AUTO_WINDOW_STEP_MINUTES) - 1,
                        onValueChangeFinished = {
                            onAutoWindowMinutesChange(sliderMinutes)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("greeting_window_slider")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${GreetingSettings.MIN_AUTO_WINDOW_MINUTES} دقیقه",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${GreetingSettings.MAX_SLIDER_AUTO_WINDOW_MINUTES} دقیقه",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "رفتار پس از این بازه",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GreetingSettings.LATE_MODE_OPTIONS.forEach { option ->
                            val isSelected = settings.lateMode == option
                            val optionLabel = if (option == ChatMessageMode.OFF) "ارسال نشود" else "با تأیید"
                            val optionTag = if (option == ChatMessageMode.OFF) {
                                "greeting_late_mode_off"
                            } else {
                                "greeting_late_mode_confirm"
                            }
                            Surface(
                                onClick = { if (!isSelected) onLateModeChange(option) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                },
                                border = if (isSelected) {
                                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                } else {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .semantics { selected = isSelected }
                                    .testTag(optionTag)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        text = optionLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("greeting_timing_hint")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = liveSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.testTag("greeting_live_summary")
                    )
                }
            }

            OutlinedTextField(
                value = draftText,
                onValueChange = { updated ->
                    draftText = updated
                    textError = FarewellSettings.validateMessageText(updated)
                },
                label = { Text("متن پیام سلام") },
                isError = textError != null,
                supportingText = textError?.let { err ->
                    {
                        Text(
                            text = err,
                            modifier = Modifier.testTag("greeting_text_error")
                        )
                    }
                },
                singleLine = false,
                maxLines = 3,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("greeting_text_input")
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "متن‌های آماده سلام (انتخاب برای پر کردن)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GreetingSettings.GREETING_PRESETS.forEachIndexed { index, preset ->
                        val isSelected = draftText.trim() == preset
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                if (!isSelected || settings.messageText.trim() != preset) {
                                    draftText = preset
                                    textError = null
                                    onMessageSave(preset)
                                }
                            },
                            label = {
                                Text(
                                    text = preset,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("greeting_preset_$index")
                        )
                    }
                }
            }

            Button(
                onClick = {
                    val err = FarewellSettings.validateMessageText(draftText)
                    if (err != null) {
                        textError = err
                    } else {
                        textError = null
                        onMessageSave(draftText.trim())
                    }
                },
                enabled = isDirty && textError == null,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("greeting_save_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(if (isDirty) "ذخیره پیام سلام" else "ذخیره شده")
            }
        }
    }
}

/**
 * Independent settings card for the farewell (خداحافظی) message.
 * Default message text is «خسته نباشید»; «خداقوت» is offered as an optional preset chip.
 * Changing anything here only invokes [onModeChange] or [onSettingsSave] and never alters greeting settings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FarewellSettingsCard(
    settings: FarewellSettings,
    onModeChange: (ChatMessageMode) -> Unit,
    onSettingsSave: (FarewellSettings) -> Unit,
    modifier: Modifier = Modifier,
    onResetDefaults: () -> Unit = {}
) {
    var draftText by rememberSaveable { mutableStateOf(settings.messageText) }
    var draftCount by rememberSaveable { mutableStateOf(settings.requiredDistinctSenders.toString()) }
    var draftWindow by rememberSaveable { mutableStateOf(settings.windowSeconds.toString()) }

    var textError by remember { mutableStateOf<String?>(null) }
    var countError by remember { mutableStateOf<String?>(null) }
    var windowError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(settings.messageText) {
        draftText = settings.messageText
        textError = null
    }
    LaunchedEffect(settings.requiredDistinctSenders) {
        draftCount = settings.requiredDistinctSenders.toString()
        countError = null
    }
    LaunchedEffect(settings.windowSeconds) {
        draftWindow = settings.windowSeconds.toString()
        windowError = null
    }

    val (parsedCount, liveCountErr) = FarewellSettings.validateDistinctSenders(draftCount)
    val (parsedWindow, liveWindowErr) = FarewellSettings.validateWindowSeconds(draftWindow)
    val liveTextErr = FarewellSettings.validateMessageText(draftText)

    val hasAnyError = liveTextErr != null || liveCountErr != null || liveWindowErr != null
    val isDirty = draftText.trim() != settings.messageText.trim() ||
        parsedCount != settings.requiredDistinctSenders ||
        parsedWindow != settings.windowSeconds
    val liveSummary = settings.copy(
        messageText = draftText.trim().ifEmpty { FarewellSettings.DEFAULT_FAREWELL_TEXT },
        requiredDistinctSenders = parsedCount ?: settings.requiredDistinctSenders,
        windowSeconds = parsedWindow ?: settings.windowSeconds
    ).summaryFa()
    val isDefault = settings == FarewellSettings() && !isDirty

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("farewell_settings_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Forum,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(7.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "پیام خداحافظی",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "ارسال بر اساس پیام‌های پایان کلاس در چت",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(
                    onClick = {
                        val defaults = FarewellSettings()
                        draftText = defaults.messageText
                        draftCount = defaults.requiredDistinctSenders.toString()
                        draftWindow = defaults.windowSeconds.toString()
                        textError = null
                        countError = null
                        windowError = null
                        onResetDefaults()
                    },
                    enabled = !isDefault,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("farewell_reset_defaults_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.RestartAlt,
                        contentDescription = "بازگشت به پیش‌فرض خداحافظی",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("پیش‌فرض", style = MaterialTheme.typography.labelSmall)
                }
            }

            ChatModeSelectorRow(
                selectedMode = settings.mode,
                onSelectMode = onModeChange,
                tagPrefix = "farewell_mode"
            )

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = liveSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.testTag("farewell_live_summary")
                    )
                }
            }

            OutlinedTextField(
                value = draftText,
                onValueChange = { updated ->
                    draftText = updated
                    textError = FarewellSettings.validateMessageText(updated)
                },
                label = { Text("متن پیام خداحافظی") },
                isError = textError != null,
                supportingText = textError?.let { err ->
                    {
                        Text(
                            text = err,
                            modifier = Modifier.testTag("farewell_text_error")
                        )
                    }
                },
                singleLine = false,
                maxLines = 3,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("farewell_text_input")
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "متن‌های آماده (انتخاب برای پر کردن)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FarewellSettings.FAREWELL_PRESETS.forEachIndexed { index, preset ->
                        val isSelected = draftText.trim() == preset
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                if (!isSelected || settings.messageText.trim() != preset) {
                                    draftText = preset
                                    textError = null
                                    // Persist preset immediately using current valid thresholds (never altering greeting)
                                    val safeCount = parsedCount ?: settings.requiredDistinctSenders
                                    val safeWindow = parsedWindow ?: settings.windowSeconds
                                    onSettingsSave(
                                        settings.copy(
                                            messageText = preset,
                                            requiredDistinctSenders = safeCount,
                                            windowSeconds = safeWindow
                                        )
                                    )
                                }
                            },
                            label = {
                                Text(
                                    text = preset,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("farewell_preset_$index")
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top
            ) {
                OutlinedTextField(
                    value = draftCount,
                    onValueChange = { updated ->
                        draftCount = updated
                        countError = FarewellSettings.validateDistinctSenders(updated).second
                    },
                    label = { Text("تعداد نفرات") },
                    placeholder = { Text("۳") },
                    isError = countError != null,
                    supportingText = {
                        Text(
                            text = countError ?: "${FarewellSettings.MIN_DISTINCT_SENDERS} تا ${FarewellSettings.MAX_DISTINCT_SENDERS} نفر",
                            modifier = Modifier.testTag(if (countError != null) "farewell_count_error" else "farewell_count_hint")
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("farewell_count_input")
                )

                OutlinedTextField(
                    value = draftWindow,
                    onValueChange = { updated ->
                        draftWindow = updated
                        windowError = FarewellSettings.validateWindowSeconds(updated).second
                    },
                    label = { Text("بازه (ثانیه)") },
                    placeholder = { Text("۶۰") },
                    isError = windowError != null,
                    supportingText = {
                        Text(
                            text = windowError ?: "${FarewellSettings.MIN_WINDOW_SECONDS} تا ${FarewellSettings.MAX_WINDOW_SECONDS} ثانیه",
                            modifier = Modifier.testTag(if (windowError != null) "farewell_window_error" else "farewell_window_hint")
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("farewell_window_input")
                )
            }

            Text(
                text = "هر زمان این تعداد نفر مختلف در بازه زمانی انتخاب‌شده پیام خداحافظی بفرستند، مطابق حالت انتخاب‌شده عمل می‌شود.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = {
                    val tErr = FarewellSettings.validateMessageText(draftText)
                    val (cVal, cErr) = FarewellSettings.validateDistinctSenders(draftCount)
                    val (wVal, wErr) = FarewellSettings.validateWindowSeconds(draftWindow)
                    textError = tErr
                    countError = cErr
                    windowError = wErr
                    if (tErr == null && cVal != null && wVal != null) {
                        onSettingsSave(
                            settings.copy(
                                messageText = draftText.trim(),
                                requiredDistinctSenders = cVal,
                                windowSeconds = wVal
                            )
                        )
                    }
                },
                enabled = isDirty && !hasAnyError,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("farewell_save_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(if (isDirty) "ذخیره پیام خداحافظی" else "ذخیره شده")
            }
        }
    }
}

@Composable
private fun ChatModeSelectorRow(
    selectedMode: ChatMessageMode,
    onSelectMode: (ChatMessageMode) -> Unit,
    tagPrefix: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ChatMessageMode.entries.forEach { mode ->
            val isSelected = selectedMode == mode
            Surface(
                onClick = { if (!isSelected) onSelectMode(mode) },
                shape = RoundedCornerShape(12.dp),
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                },
                border = if (isSelected) {
                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                } else {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .semantics { selected = isSelected }
                    .testTag("${tagPrefix}_${mode.name.lowercase()}")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = mode.labelFa,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
