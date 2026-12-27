package com.example.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.domain.OngoingSessionPolicy
import com.example.domain.PersianTextUtils
import com.example.domain.UserAttendanceStatus
import com.example.ui.theme.SuccessGreen

const val LIVE_PULSE_PERIOD_MS: Int = 1500

/**
 * Returns `false` when the user removed system animations (`animator_duration_scale == 0`).
 * Never crashes if Settings cannot be read.
 */
fun isSystemAnimationEnabled(context: Context): Boolean {
    return runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) > 0f
    }.getOrDefault(true)
}

@Composable
fun rememberSystemAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) { isSystemAnimationEnabled(context) }
}

/**
 * Deterministic button label for a live class strictly driven by [UserAttendanceStatus]:
 * - Not entered yet (`IDLE` / `ERROR`) -> «ورود به کلاس»
 * - Exited by user (`LEFT_BY_USER`) -> «ورود مجدد»
 * - Currently inside session (`ACTIVE_LISTENING` / `JOINING`) -> «بازگشت به کلاس»
 */
fun liveJoinButtonLabel(userStatus: UserAttendanceStatus): String {
    return when (userStatus) {
        UserAttendanceStatus.LEFT_BY_USER -> "ورود مجدد"
        UserAttendanceStatus.ACTIVE_LISTENING,
        UserAttendanceStatus.JOINING -> "بازگشت به کلاس"
        UserAttendanceStatus.IDLE,
        UserAttendanceStatus.ERROR -> "ورود به کلاس"
    }
}

/**
 * Draws a crisp vertical accent bar on the logical `start` edge:
 * right edge in RTL layouts, left edge in LTR layouts.
 */
fun Modifier.liveAccentBar(
    color: Color,
    width: Dp = 4.dp
): Modifier = drawWithContent {
    drawContent()
    val barWidthPx = width.toPx()
    val x = if (layoutDirection == LayoutDirection.Rtl) {
        size.width - barWidthPx
    } else {
        0f
    }
    drawRect(
        color = color,
        topLeft = Offset(x, 0f),
        size = Size(barWidthPx, size.height)
    )
}

/**
 * Soft pulsing green live indicator:
 * - Steady 8.dp green center dot.
 * - Soft expanding/fading halo ring with a ~1.5s cycle when [animationsEnabled] is true.
 * - Respects system reduced motion (`animator_duration_scale == 0`) by rendering a static lamp.
 */
@Composable
fun LiveGreenLamp(
    modifier: Modifier = Modifier,
    animationsEnabled: Boolean = rememberSystemAnimationsEnabled(),
    contentDescription: String = "لامپ سبز کلاس زنده"
) {
    val motionDescription = if (animationsEnabled) "پالس‌زن" else "ثابت"
    Box(
        modifier = modifier
            .size(18.dp)
            .semantics {
                this.contentDescription = contentDescription
                this.stateDescription = motionDescription
            },
        contentAlignment = Alignment.Center
    ) {
        if (animationsEnabled) {
            val infiniteTransition = rememberInfiniteTransition(label = "live_green_lamp_pulse")
            val progress by infiniteTransition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = LIVE_PULSE_PERIOD_MS, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "live_halo_progress"
            )
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .graphicsLayer {
                        val scale = 0.9f + progress * 0.9f
                        scaleX = scale
                        scaleY = scale
                        alpha = (1f - progress) * 0.55f
                    }
                    .clip(CircleShape)
                    .background(SuccessGreen)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(SuccessGreen.copy(alpha = 0.20f))
            )
        }
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(SuccessGreen)
        )
    }
}

/**
 * Thin linear elapsed-time progress bar + server-clock remaining time text.
 */
@Composable
fun LiveProgressSection(
    sessionId: String,
    progress: OngoingSessionPolicy.LiveSessionProgress,
    modifier: Modifier = Modifier
) {
    val fraction = progress.elapsedFraction.coerceIn(0f, 1f)
    val percentText = "${PersianTextUtils.toPersianDigits(progress.percent.coerceIn(0, 100).toString())}٪"
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = progress.remainingLabelFa,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = SuccessGreen,
                modifier = Modifier.testTag("live_remaining_time_$sessionId")
            )
            Text(
                text = percentText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = SuccessGreen,
                modifier = Modifier.testTag("live_progress_percent_$sessionId")
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(SuccessGreen.copy(alpha = 0.16f))
                .testTag("live_progress_bar_$sessionId")
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = fraction,
                        range = 0f..1f
                    )
                }
        ) {
            if (fraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(99.dp))
                        .background(SuccessGreen)
                )
            }
        }
    }
}

@Composable
fun TinyInfoBadge(
    label: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        modifier = modifier.semantics(mergeDescendants = true) {}
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = contentColor
            )
        }
    }
}
