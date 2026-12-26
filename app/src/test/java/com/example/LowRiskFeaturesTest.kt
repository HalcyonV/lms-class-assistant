package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.domain.ActivityLogEntry
import com.example.domain.AppSettings
import com.example.domain.BedtimeReadinessEvaluator
import com.example.domain.LmsLoginCheckState
import com.example.domain.LogCategory
import com.example.domain.LogFilter
import com.example.domain.ReadinessItemId
import com.example.domain.ReadinessStatus
import com.example.domain.SafeLogSanitizer
import com.example.scheduler.ClassScheduler
import com.example.session.QuickCommentAction
import com.example.session.QuickCommentConfirmController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LowRiskFeaturesTest {

    // --- 1) Quick comment confirmation ---

    @Test
    fun `quick comment confirmation defaults on and cancel sends nothing`() {
        assertTrue(AppSettings().confirmBeforeQuickComment)

        val controller = QuickCommentConfirmController()
        val show = controller.onChipClicked(
            chipIndex = 1,
            rawText = "  خسته نباشید استاد  ",
            confirmEnabled = true,
            sessionClosed = false
        )
        assertTrue(show is QuickCommentAction.ShowConfirm)
        assertEquals("خسته نباشید استاد", (show as QuickCommentAction.ShowConfirm).pending.text)
        assertNotNull(controller.pending)

        controller.onCancel()
        assertNull(controller.pending)
        assertEquals(QuickCommentAction.Ignore, controller.onConfirm(sessionClosed = false))
    }

    @Test
    fun `quick comment confirm sends exactly once and blocks double tap`() {
        val controller = QuickCommentConfirmController()
        val firstTap = controller.onChipClicked(2, "ممنون استاد", confirmEnabled = true, sessionClosed = false)
        assertTrue(firstTap is QuickCommentAction.ShowConfirm)

        // Second tap on chip while dialog is open is ignored
        assertEquals(
            QuickCommentAction.Ignore,
            controller.onChipClicked(2, "ممنون استاد", confirmEnabled = true, sessionClosed = false)
        )

        // First confirm dispatches once
        val sent = controller.onConfirm(sessionClosed = false)
        assertTrue(sent is QuickCommentAction.SendNow)
        assertEquals(2, (sent as QuickCommentAction.SendNow).chipIndex)
        assertEquals("ممنون استاد", sent.text)

        // Double-tap on confirm does NOT resend
        assertEquals(QuickCommentAction.Ignore, controller.onConfirm(sessionClosed = false))
    }

    @Test
    fun `quick comment confirmation dismisses when class ends mid-dialog`() {
        val controller = QuickCommentConfirmController()
        assertTrue(controller.onChipClicked(0, "صدا واضح است", confirmEnabled = true, sessionClosed = false) is QuickCommentAction.ShowConfirm)

        // Class closes while dialog is showing
        controller.onSessionClosed()
        assertNull(controller.pending)
        assertEquals(QuickCommentAction.Ignore, controller.onConfirm(sessionClosed = true))

        // Even if sessionClosed arrives on confirm directly
        controller.onChipClicked(0, "صدا واضح است", confirmEnabled = true, sessionClosed = false)
        assertEquals(QuickCommentAction.Ignore, controller.onConfirm(sessionClosed = true))
        assertNull(controller.pending)
    }

    @Test
    fun `quick comment bypasses dialog when confirmation setting is turned off`() {
        val controller = QuickCommentConfirmController()
        val action = controller.onChipClicked(
            chipIndex = 3,
            rawText = "صدا قطع و وصل می‌شود",
            confirmEnabled = false,
            sessionClosed = false
        )
        assertTrue(action is QuickCommentAction.SendNow)
        assertEquals("صدا قطع و وصل می‌شود", (action as QuickCommentAction.SendNow).text)
        assertNull(controller.pending)
    }

    // --- 2) Bedtime readiness checklist ---

    @Test
    fun `bedtime readiness never shows green for unknown, unverified, or stale states`() {
        val now = 24 * 60 * 60_000L
        val report = BedtimeReadinessEvaluator.evaluate(
            hasCredentials = true,
            loginCheckState = LmsLoginCheckState.UNKNOWN,
            loginVerifiedAtMillis = 0L,
            exactAlarmGranted = null,
            fullScreenIntentGranted = null,
            batteryUnrestricted = null,
            notificationsGranted = null,
            nowMillis = now
        )
        assertEquals(5, report.items.size)
        assertEquals(0, report.readyCount)
        assertFalse(report.allReady)
        assertTrue(report.items.all { it.status == ReadinessStatus.UNKNOWN })

        // Stale verified login (>12 hours old) must turn UNKNOWN, never READY
        val staleReport = BedtimeReadinessEvaluator.evaluate(
            hasCredentials = true,
            loginCheckState = LmsLoginCheckState.VERIFIED,
            loginVerifiedAtMillis = now - BedtimeReadinessEvaluator.MAX_LOGIN_VERIFICATION_AGE_MILLIS - 1_000L,
            exactAlarmGranted = true,
            fullScreenIntentGranted = true,
            batteryUnrestricted = true,
            notificationsGranted = true,
            nowMillis = now
        )
        val loginItem = staleReport.items.first { it.id == ReadinessItemId.LMS_LOGIN }
        assertEquals(ReadinessStatus.UNKNOWN, loginItem.status)
        assertEquals(4, staleReport.readyCount)
    }

    @Test
    fun `bedtime readiness distinguishes missing, ready, and failed login accurately`() {
        val now = 10_000_000L
        val missingReport = BedtimeReadinessEvaluator.evaluate(
            hasCredentials = false,
            loginCheckState = LmsLoginCheckState.VERIFIED,
            loginVerifiedAtMillis = now,
            exactAlarmGranted = false,
            fullScreenIntentGranted = false,
            batteryUnrestricted = false,
            notificationsGranted = false,
            nowMillis = now
        )
        assertTrue(missingReport.items.all { it.status == ReadinessStatus.MISSING })
        assertEquals(0, missingReport.readyCount)

        val readyReport = BedtimeReadinessEvaluator.evaluate(
            hasCredentials = true,
            loginCheckState = LmsLoginCheckState.VERIFIED,
            loginVerifiedAtMillis = now - 60_000L,
            exactAlarmGranted = true,
            fullScreenIntentGranted = true,
            batteryUnrestricted = true,
            notificationsGranted = true,
            nowMillis = now
        )
        assertTrue(readyReport.allReady)
        assertEquals(5, readyReport.readyCount)
    }

    @Test
    fun `nullable notification check detects missing runtime permission on Android 13+`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowApp = Shadows.shadowOf(context as Application)
        shadowApp.denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val grantedWhenDenied = ClassScheduler.checkNotificationsGrantedNullable(context)
        assertFalse(grantedWhenDenied == true)
    }

    @Test
    @Config(sdk = [31])
    fun `nullable full-screen intent check returns true on Android 12`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(true, ClassScheduler.checkFullScreenIntentGrantedNullable(context))
    }

    // --- 3) Log filters & safe redacted copy ---

    @Test
    fun `log filters support all five categories and exclude dry-run entries`() {
        val entries = listOf(
            ActivityLogEntry(id = 1, timestampMillis = 1_000L, category = LogCategory.SESSION, message = "ورود موفق"),
            ActivityLogEntry(id = 2, timestampMillis = 2_000L, category = LogCategory.MESSAGE, message = "سلام ارسال شد"),
            ActivityLogEntry(id = 3, timestampMillis = 3_000L, category = LogCategory.SCHEDULE, message = "آلارم ثبت شد"),
            ActivityLogEntry(id = 4, timestampMillis = 4_000L, category = LogCategory.ERROR, message = "خطای شبکه"),
            ActivityLogEntry(id = 5, timestampMillis = 5_000L, category = LogCategory.DRY_RUN, message = "تست", isDryRun = true)
        )

        assertEquals(listOf("همه", "جلسه", "پیام", "زمان‌بندی", "خطا"), LogFilter.entries.map { it.labelFa })
        assertEquals(4, SafeLogSanitizer.filterLogs(entries, LogFilter.ALL).size)
        assertEquals(listOf(1L), SafeLogSanitizer.filterLogs(entries, LogFilter.SESSION).map { it.id })
        assertEquals(listOf(2L), SafeLogSanitizer.filterLogs(entries, LogFilter.MESSAGE).map { it.id })
        assertEquals(listOf(3L), SafeLogSanitizer.filterLogs(entries, LogFilter.SCHEDULE).map { it.id })
        assertEquals(listOf(4L), SafeLogSanitizer.filterLogs(entries, LogFilter.ERROR).map { it.id })
    }

    @Test
    fun `safe log copy strips passwords, cookies, session tokens, and auth headers`() {
        val logs = listOf(
            ActivityLogEntry(
                id = 1,
                timestampMillis = 10_000L,
                category = LogCategory.ERROR,
                message = """
                    URL: https://vc154.ui.ac.ir/html5client/?sessionToken=SUPER_SECRET_TOKEN&lang=fa
                    password=MySecretPass123
                    {"password":"JsonPassword99","token":"JsonToken77"}
                    Cookie: MoodleSession=abc123def456; PHPSESSID=xyz987
                    Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig
                    sesskey=KLMN5544 رمز عبور: HiddenFaPass
                """.trimIndent(),
                classTitle = "ریاضی عمومی"
            )
        )

        val safeOutput = SafeLogSanitizer.buildSafeCopyableLogsText(
            logs = logs,
            filter = LogFilter.ALL,
            diagnosticText = "آدرس: https://lms3.ui.ac.ir/join?token=DiagSecretToken"
        )

        assertFalse(safeOutput.contains("SUPER_SECRET_TOKEN"))
        assertFalse(safeOutput.contains("MySecretPass123"))
        assertFalse(safeOutput.contains("JsonPassword99"))
        assertFalse(safeOutput.contains("JsonToken77"))
        assertFalse(safeOutput.contains("abc123def456"))
        assertFalse(safeOutput.contains("xyz987"))
        assertFalse(safeOutput.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(safeOutput.contains("KLMN5544"))
        assertFalse(safeOutput.contains("HiddenFaPass"))
        assertFalse(safeOutput.contains("DiagSecretToken"))
        assertTrue(safeOutput.contains("***"))
        assertTrue(safeOutput.contains("ریاضی عمومی"))
    }
}
