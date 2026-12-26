package com.example.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.AlertDialog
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
import com.example.domain.OperationMode
import com.example.domain.ReadinessItemId
import com.example.domain.SchedulerSnapshot
import com.example.ui.theme.SuccessGreen

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    schedulerSnapshot: SchedulerSnapshot,
    hasCredentials: Boolean,
    maskedUsername: String?,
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
    onConfirmBeforeQuickCommentChange: (Boolean) -> Unit = {}
) {
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showQuickCommentsDialog by remember { mutableStateOf(false) }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("خروج و پاک‌سازی داده‌ها؟") },
            text = { Text("اطلاعات ورود، نشست و کلاس‌های ذخیره‌شده پاک می‌شوند.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onLogoutClearAll()
                        showLogoutDialog = false
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("پاک‌سازی") }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) { Text("انصراف") }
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
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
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
            SettingsCard(title = "حساب LMS") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = if (hasCredentials) maskedUsername ?: "متصل" else "وارد نشده‌اید",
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
                    Text(if (hasCredentials) "تغییر حساب" else "ورود به LMS")
                }
                TextButton(
                    onClick = onOpenWebViewLogin,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_webview_login_button")
                ) {
                    Text("ورود از صفحه LMS")
                }
                if (hasCredentials) {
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
                        onClick = { onOperationModeChange(mode) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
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
                                onClick = { onOperationModeChange(mode) }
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
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                ToggleRow(
                    title = "پیام‌های خودکار چت",
                    checked = settings.greetingEnabled,
                    onCheckedChange = onGreetingChange,
                    testTag = "toggle_greeting"
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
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
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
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
                            modifier = Modifier.testTag("settings_edit_quick_comments_button")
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
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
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
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                PermissionRow(
                    icon = Icons.Filled.Alarm,
                    title = "آلارم دقیق",
                    hintWhenMissing = "برای ورود به‌موقع ۳ دقیقه قبل از شروع کلاس",
                    granted = schedulerSnapshot.exactAlarmGranted,
                    onClick = onOpenExactAlarmSettings
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                PermissionRow(
                    icon = Icons.Filled.Lock,
                    title = "نمایش تمام‌صفحه روی صفحه قفل",
                    hintWhenMissing = "برای باز شدن خودکار صفحه جلسه بدون لمس اعلان و بدون باز کردن قفل گوشی",
                    granted = schedulerSnapshot.fullScreenIntentGranted,
                    onClick = onOpenFullScreenIntentSettings
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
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
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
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
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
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
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium)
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = "فعال",
                    tint = SuccessGreen,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    "فعال",
                    style = MaterialTheme.typography.labelSmall,
                    color = SuccessGreen
                )
            }
        } else {
            TextButton(onClick = onClick) {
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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("ویرایش کامنت‌های آماده") },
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
                    modifier = Modifier.testTag("quick_comment_reset_button")
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("بازگشت به پیش‌فرض")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val cleaned = buildList {
                        draft.forEach { if (it.isNotBlank()) add(it.trim()) }
                        if (newComment.isNotBlank()) add(newComment.trim())
                    }
                    if (cleaned.isNotEmpty()) onSave(cleaned) else onDismiss()
                },
                modifier = Modifier.testTag("quick_comment_save_button")
            ) { Text("ذخیره") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("انصراف") }
        }
    )
}
