package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.AppSettings
import com.example.domain.BedtimeReadinessReport
import com.example.domain.ChatMessageMode
import com.example.domain.FarewellSettings
import com.example.domain.OperationMode
import com.example.domain.ReadinessItemId
import com.example.domain.SchedulerSnapshot
import com.example.ui.theme.SuccessContainer
import com.example.ui.theme.SuccessGreen

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    schedulerSnapshot: SchedulerSnapshot,
    hasCredentials: Boolean,
    maskedUsername: String?,
    hasActiveSession: Boolean = hasCredentials,
    onOperationModeChange: (OperationMode) -> Unit,
    onGreetingChange: (Boolean) -> Unit,
    onJoinAudioChange: (Boolean) -> Unit,
    onOpenLogin: () -> Unit,
    onOpenWebViewLogin: () -> Unit,
    onLogoutClearAll: () -> Unit,
    onSaveQuickComments: (List<String>) -> Unit,
    onResetQuickComments: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenFullScreenIntentSettings: () -> Unit = {},
    bedtimeReadiness: BedtimeReadinessReport? = null,
    onReadinessItemClick: (ReadinessItemId) -> Unit = {},
    onConfirmBeforeQuickCommentChange: (Boolean) -> Unit = {},
    onGreetingModeChange: (ChatMessageMode) -> Unit = {},
    onGreetingMessageSave: (String) -> Unit = {},
    onGreetingAutoWindowChange: (Int) -> Unit = {},
    onGreetingLateModeChange: (ChatMessageMode) -> Unit = {},
    onGreetingResetDefaults: () -> Unit = {},
    onFarewellModeChange: (ChatMessageMode) -> Unit = {},
    onFarewellSettingsSave: (FarewellSettings) -> Unit = {},
    onFarewellResetDefaults: () -> Unit = {}
) {
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showQuickCommentsDialog by remember { mutableStateOf(false) }

    if (showLogoutDialog) {
        NimkatAlertDialog(
            title = "خروج و پاک‌سازی داده‌ها؟",
            icon = Icons.AutoMirrored.Filled.Logout,
            isDestructive = true,
            confirmText = "پاک‌سازی",
            onDismissRequest = { showLogoutDialog = false },
            onConfirm = {
                onLogoutClearAll()
                showLogoutDialog = false
            },
            text = {
                Text(
                    text = "اطلاعات ورود، نشست و کلاس‌های ذخیره‌شده پاک می‌شوند.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        )
    }

    if (showQuickCommentsDialog) {
        QuickCommentsEditorDialog(
            initialComments = settings.quickComments,
            onDismiss = { showQuickCommentsDialog = false },
            onSave = { updated ->
                onSaveQuickComments(updated)
                showQuickCommentsDialog = false
            },
            onReset = {
                onResetQuickComments()
                showQuickCommentsDialog = false
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_screen_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (bedtimeReadiness != null) {
            item {
                BedtimeReadinessCard(
                    report = bedtimeReadiness,
                    onItemClick = onReadinessItemClick
                )
            }
        }

        item {
            GreetingSettingsCard(
                settings = settings.greetingSettings,
                onModeChange = onGreetingModeChange,
                onMessageSave = onGreetingMessageSave,
                onAutoWindowMinutesChange = onGreetingAutoWindowChange,
                onLateModeChange = onGreetingLateModeChange,
                onResetDefaults = onGreetingResetDefaults
            )
        }

        item {
            FarewellSettingsCard(
                settings = settings.farewellSettings,
                onModeChange = onFarewellModeChange,
                onSettingsSave = onFarewellSettingsSave,
                onResetDefaults = onFarewellResetDefaults
            )
        }

        item {
            SettingsCard(title = "حساب LMS") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = if (hasActiveSession) maskedUsername ?: "نشست فعال" else "وارد نشده‌اید",
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = onOpenLogin,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_login_button")
                ) {
                    Text(if (hasActiveSession) "تغییر حساب" else "ورود به LMS")
                }
                TextButton(
                    onClick = onOpenWebViewLogin,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_webview_login_button")
                ) {
                    Text("ورود از صفحه LMS")
                }
                if (hasActiveSession) {
                    OutlinedButton(
                        onClick = { showLogoutDialog = true },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_logout_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("خروج و پاک‌سازی")
                    }
                }
            }
        }

        item {
            SettingsCard(title = "روش ورود و پیام‌ها") {
                OperationMode.entries.forEach { mode ->
                    val selected = settings.operationMode == mode
                    Surface(
                        onClick = { if (!selected) onOperationModeChange(mode) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = if (selected) {
                            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                        } else {
                            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("mode_option_${mode.name.lowercase()}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { if (!selected) onOperationModeChange(mode) }
                            )
                            Column(modifier = Modifier.weight(1f).padding(start = 6.dp)) {
                                Text(
                                    text = mode.labelFa,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                Text(
                                    text = mode.descriptionFa,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                ToggleRow(
                    title = "اتصال خودکار صوت (تنها شنونده)",
                    checked = settings.joinAudioEnabled,
                    onCheckedChange = onJoinAudioChange,
                    testTag = "toggle_join_audio"
                )
            }
        }

        // Editable Quick Comments card: header edit button + clean pill chips (never looks like checkboxes)
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.5.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "کامنت‌های آماده",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        TextButton(
                            onClick = { showQuickCommentsDialog = true },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("settings_edit_quick_comments_button")
                        ) {
                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("ویرایش")
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        settings.quickComments.forEach { comment ->
                            Surface(
                                shape = RoundedCornerShape(99.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            ) {
                                Text(
                                    text = comment,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 2.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                    ToggleRow(
                        title = "تأیید قبل از ارسال کامنت آماده",
                        checked = settings.confirmBeforeQuickComment,
                        onCheckedChange = onConfirmBeforeQuickCommentChange,
                        testTag = "toggle_confirm_quick_comment"
                    )
                    Text(
                        text = "پیام‌های خودکار «سلام» و «خسته نباشید» منتظر این تأیید نمی‌مانند.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            SettingsCard(title = "مجوزها") {
                PermissionRow(
                    icon = Icons.Filled.Notifications,
                    title = "اعلان‌ها",
                    hintWhenMissing = "برای نمایش نوار وضعیت فعال هنگام کلاس",
                    granted = schedulerSnapshot.notificationsGranted,
                    onClick = onRequestNotificationPermission
                )
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                PermissionRow(
                    icon = Icons.Filled.Alarm,
                    title = "آلارم دقیق",
                    hintWhenMissing = "برای ورود به‌موقع ۳ دقیقه قبل از شروع کلاس",
                    granted = schedulerSnapshot.exactAlarmGranted,
                    onClick = onOpenExactAlarmSettings
                )
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                PermissionRow(
                    icon = Icons.Filled.Lock,
                    title = "نمایش تمام‌صفحه روی صفحه قفل",
                    hintWhenMissing = "برای باز شدن خودکار صفحه جلسه بدون لمس اعلان و بدون باز کردن قفل گوشی",
                    granted = schedulerSnapshot.fullScreenIntentGranted,
                    onClick = onOpenFullScreenIntentSettings
                )
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                PermissionRow(
                    icon = Icons.Filled.BatterySaver,
                    title = "معافیت باتری",
                    hintWhenMissing = "برای جلوگیری از بسته‌شدن دستیار در پس‌زمینه",
                    granted = schedulerSnapshot.batteryUnrestricted,
                    onClick = onOpenBatterySettings
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.5.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(2.dp))
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f).padding(end = 12.dp)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun PermissionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    hintWhenMissing: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(
                        if (granted) SuccessContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (granted) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (!granted) {
                    Text(
                        hintWhenMissing,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (granted) {
            Surface(
                shape = RoundedCornerShape(99.dp),
                color = SuccessContainer
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = "فعال",
                        tint = SuccessGreen,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        "فعال",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = SuccessGreen
                    )
                }
            }
        } else {
            TextButton(
                onClick = onClick,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(
                    Icons.Filled.WarningAmber,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("فعال‌سازی")
            }
        }
    }
}

@Composable
private fun QuickCommentsEditorDialog(
    initialComments: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
    onReset: () -> Unit
) {
    val draft = remember(initialComments) {
        mutableStateListOf<String>().apply { addAll(initialComments) }
    }
    var newComment by remember { mutableStateOf("") }

    NimkatAlertDialog(
        title = "ویرایش کامنت‌های آماده",
        icon = Icons.Filled.Edit,
        onDismissRequest = onDismiss,
        confirmText = "ذخیره",
        confirmModifier = Modifier.testTag("quick_comment_save_button"),
        onConfirm = {
            val cleaned = buildList {
                draft.forEach { if (it.isNotBlank()) add(it.trim()) }
                if (newComment.isNotBlank()) add(newComment.trim())
            }
            if (cleaned.isNotEmpty()) onSave(cleaned) else onDismiss()
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                draft.forEachIndexed { index, text ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        OutlinedTextField(
                            value = text,
                            onValueChange = { draft[index] = it },
                            singleLine = true,
                            shape = NimkatDialogDefaults.FieldShape,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_comment_field_$index")
                        )
                        IconButton(
                            onClick = { if (draft.size > 1) draft.removeAt(index) },
                            enabled = draft.size > 1,
                            modifier = Modifier.testTag("quick_comment_delete_$index")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = "حذف کامنت",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OutlinedTextField(
                        value = newComment,
                        onValueChange = { newComment = it },
                        placeholder = { Text("کامنت جدید...") },
                        singleLine = true,
                        shape = NimkatDialogDefaults.FieldShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("quick_comment_new_input")
                    )
                    IconButton(
                        onClick = {
                            val clean = newComment.trim()
                            if (clean.isNotEmpty()) {
                                draft.add(clean)
                                newComment = ""
                            }
                        },
                        modifier = Modifier.testTag("quick_comment_add_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = "افزودن کامنت",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                TextButton(
                    onClick = onReset,
                    shape = NimkatDialogDefaults.ButtonShape,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("quick_comment_reset_button")
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("بازگشت به پیش‌فرض")
                }
            }
        }
    )
}
