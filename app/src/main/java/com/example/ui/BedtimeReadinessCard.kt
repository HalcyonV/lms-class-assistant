package com.example.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.BedtimeReadinessReport
import com.example.domain.PersianTextUtils
import com.example.domain.ReadinessItem
import com.example.domain.ReadinessItemId
import com.example.domain.ReadinessStatus
import com.example.ui.theme.SuccessContainer
import com.example.ui.theme.SuccessGreen

/**
 * Compact pre-sleep checklist verifying real LMS login status and Android wake-up permissions.
 * Green checks are displayed ONLY when a check is positively verified; missing checks are red
 * and unknown/unverified checks are amber. Every non-green row opens its exact settings/fix flow.
 */
@Composable
fun BedtimeReadinessCard(
    report: BedtimeReadinessReport,
    onItemClick: (ReadinessItemId) -> Unit,
    modifier: Modifier = Modifier
) {
    val summaryBg = when {
        report.allReady -> SuccessContainer
        report.items.any { it.status == ReadinessStatus.MISSING } -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val summaryFg = when {
        report.allReady -> SuccessGreen
        report.items.any { it.status == ReadinessStatus.MISSING } -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    val summaryText = "${PersianTextUtils.toPersianDigits(report.readyCount.toString())} از ${PersianTextUtils.toPersianDigits(report.items.size.toString())} آماده"

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("bedtime_readiness_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.NightlightRound,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "چک‌لیست قبل از خواب",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = summaryBg
                ) {
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = summaryFg,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            report.items.forEachIndexed { index, item ->
                if (index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                }
                ReadinessItemRow(
                    item = item,
                    onClick = { onItemClick(item.id) }
                )
            }
        }
    }
}

@Composable
private fun ReadinessItemRow(
    item: ReadinessItem,
    onClick: () -> Unit
) {
    val clickable = item.status != ReadinessStatus.READY
    val statusColor = when (item.status) {
        ReadinessStatus.READY -> SuccessGreen
        ReadinessStatus.MISSING -> MaterialTheme.colorScheme.error
        ReadinessStatus.UNKNOWN -> MaterialTheme.colorScheme.secondary
    }
    val statusBg = when (item.status) {
        ReadinessStatus.READY -> SuccessContainer
        ReadinessStatus.MISSING -> MaterialTheme.colorScheme.errorContainer
        ReadinessStatus.UNKNOWN -> MaterialTheme.colorScheme.secondaryContainer
    }
    val statusIcon = when (item.status) {
        ReadinessStatus.READY -> Icons.Filled.CheckCircle
        ReadinessStatus.MISSING -> Icons.Filled.ErrorOutline
        ReadinessStatus.UNKNOWN -> Icons.AutoMirrored.Filled.HelpOutline
    }
    val itemIcon = when (item.id) {
        ReadinessItemId.LMS_LOGIN -> Icons.Filled.Lock
        ReadinessItemId.EXACT_ALARM -> Icons.Filled.Alarm
        ReadinessItemId.FULL_SCREEN_INTENT -> Icons.Filled.Lock
        ReadinessItemId.BATTERY_UNRESTRICTED -> Icons.Filled.BatterySaver
        ReadinessItemId.NOTIFICATIONS -> Icons.Filled.Notifications
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .then(if (clickable) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp, vertical = 8.dp)
            .testTag("readiness_item_${item.id.name.lowercase()}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = itemIcon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = item.titleFa,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = item.detailFa,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Surface(
            shape = RoundedCornerShape(99.dp),
            color = statusBg
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = item.status.labelFa,
                    tint = statusColor,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (clickable && item.actionLabelFa.isNotBlank()) item.actionLabelFa else item.status.labelFa,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
            }
        }
    }
}
