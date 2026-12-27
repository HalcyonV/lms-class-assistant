package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.AppUpdateBannerState
import com.example.domain.PersianTextUtils
import com.example.domain.UpdateBannerKind

/**
 * In-app update banner that opens only the official download page externally.
 * Does NOT request `REQUEST_INSTALL_PACKAGES` or perform in-app APK installation.
 */
@Composable
fun AppUpdateBanner(
    state: AppUpdateBannerState,
    onDownloadClick: (String) -> Unit,
    onDismissClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (state.kind == UpdateBannerKind.NONE) return

    val isRequired = state.kind == UpdateBannerKind.REQUIRED
    val containerColor = if (isRequired) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val contentColor = if (isRequired) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }
    val borderColor = if (isRequired) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    }
    val versionLabel = state.remoteVersionName?.takeIf { it.isNotBlank() }
        ?: "کد ${PersianTextUtils.toPersianDigits(state.remoteVersionCode.toString())}"

    val title = if (isRequired) {
        "به‌روزرسانی ضروری برنامه"
    } else {
        "نسخه جدید در دسترس است ($versionLabel)"
    }
    val message = if (isRequired) {
        "نسخه فعلی دیگر پشتیبانی نمی‌شود (حداقل کد نسخه لازم: ${PersianTextUtils.toPersianDigits(state.minSupportedVersionCode.toString())}). برای ادامه، نسخه جدید ($versionLabel) را از صفحه دانلود دریافت کنید."
    } else {
        "برای دریافت نسخه جدید، صفحه دانلود رسمی برنامه باز می‌شود."
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("app_update_banner")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = if (isRequired) Icons.Filled.WarningAmber else Icons.Filled.SystemUpdate,
                    contentDescription = if (isRequired) "هشدار به‌روزرسانی ضروری" else "نسخه جدید موجود است",
                    tint = contentColor,
                    modifier = Modifier.size(22.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = contentColor,
                        modifier = Modifier.testTag("update_banner_title")
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor.copy(alpha = 0.92f),
                        modifier = Modifier.testTag("update_banner_message")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!isRequired) {
                    TextButton(
                        onClick = { onDismissClick(state.remoteVersionCode) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("update_banner_dismiss_button")
                    ) {
                        Text(
                            text = "رد کردن",
                            color = contentColor
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Button(
                    onClick = { onDownloadClick(state.downloadUrl) },
                    colors = if (isRequired) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    } else {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("update_banner_download_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (isRequired) "دانلود نسخه جدید" else "دانلود")
                }
            }
        }
    }
}
