package com.example

import com.example.domain.CalendarParseResult
import com.example.domain.DiagnosticSnapshot
import com.example.domain.JalaliDateConverter
import com.example.domain.LmsCalendarParser
import com.example.domain.LmsUrlPolicy
import com.example.domain.PersianTextUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class LmsCalendarParserTest {

    // Fixed reference: Friday 4 Dey 1405 (2026-12-25) 08:00 Asia/Tehran
    private val fixedNowMillis = JalaliDateConverter.toTehranEpochMillis(2026, 12, 25, 8, 0)

    @Test
    fun `parses real UI LMS calendar HTML with Sunday 6 Dey 1405 sessions and excludes wp_init menu links`() {
        val realSampleHtml = """
            <!DOCTYPE html>
            <html lang="fa" dir="rtl">
              <head><title>تقویم کلاس‌های آنلاین - سامانه یادگیری الکترونیکی دانشگاه اصفهان</title></head>
              <body>
                <header>
                  <span class="user-name">باقی - علی</span>
                  <nav class="menu">
                    <a class="wp_init" href="/logout">خروج</a>
                    <a class="wp_init" href="/pages/notices/">اطلاعیه ها</a>
                    <a class="wp_init" href="/pages/help/">راهنمای سامانه</a>
                    <a class="wp_init" href="/pages/support/">پشتیبانی</a>
                    <a class="wp_init" href="/jaam/testroom">جلسه تست برگزاری</a>
                  </nav>
                </header>
                <main class="calendar-wrapper">
                  <div class="day-section">
                    <h4 class="day-header">شنبه - 5 دی ماه 1405</h4>
                    <div class="empty-msg">
                      <p>هیچ رخداد آنلاینی در این روز یافت نشد</p>
                    </div>
                  </div>

                  <div class="day-section">
                    <h4 class="day-header">یک‌شنبه - 6 دی ماه 1405</h4>
                    <div class="dattime">
                      <a class="wp_init" href="/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa">
                        «اندیشه اسلامی 1-جلسه 12 » شروع از ساعت 08:00 در کلاس اندیشه اسلامی 1
                      </a>
                    </div>
                    <div class="dattime">
                      <a class="wp_init" href="/jaam/joinfuture/2222222222222222bbbbbbbbbbbbbbbb">
                        «ورزش 1 برادران 11-جلسه 15 » شروع از ساعت 10:00 در کلاس ورزش 1 برادران 11
                      </a>
                    </div>
                    <div class="dattime">
                      <a class="wp_init" href="/jaam/joinfuture/3333333333333333cccccccccccccccc">
                        «آزمایشگاه مبانی برق-جلسه 8 » شروع از ساعت 14:00 در کلاس آزمایشگاه مبانی برق
                      </a>
                    </div>
                    <div class="dattime">
                      <a class="wp_init" href="/jaam/joinfuture/4444444444444444dddddddddddddddd">
                        «آشنایی با مسائل محیطی-جلسه 10 » شروع از ساعت 16:00 در کلاس آشنایی با مسائل محیطی
                      </a>
                    </div>
                  </div>

                  <div class="day-section">
                    <h4 class="day-header">دوشنبه - 7 دی ماه 1405</h4>
                    <p>هیچ رخداد آنلاینی در این روز یافت نشد</p>
                  </div>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(realSampleHtml)
        assertTrue("Expected Success but got $result", result is CalendarParseResult.Success)
        val success = result as CalendarParseResult.Success
        assertEquals("ui-lms-jaam-strict", success.strategyUsed)
        assertEquals("باقی - علی", success.userDisplayName)
        assertEquals(2, success.emptyDaysFound)
        assertEquals(3, success.dayHeadersFound)
        assertEquals(4, success.sessions.size)

        val forbiddenMenuTitles = listOf("خروج", "اطلاعیه", "راهنما", "پشتیبانی", "جلسه تست")
        success.sessions.forEach { s ->
            forbiddenMenuTitles.forEach { bad ->
                assertFalse("Menu noise leaked into sessions: ${s.title}", s.title.contains(bad))
            }
        }

        val expectedHours = listOf(8, 10, 14, 16)
        val expectedTitleFragments = listOf("اندیشه", "ورزش", "آزمایشگاه", "محیطی")
        val expectedUrls = listOf(
            "https://lms3.ui.ac.ir/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa",
            "https://lms3.ui.ac.ir/jaam/joinfuture/2222222222222222bbbbbbbbbbbbbbbb",
            "https://lms3.ui.ac.ir/jaam/joinfuture/3333333333333333cccccccccccccccc",
            "https://lms3.ui.ac.ir/jaam/joinfuture/4444444444444444dddddddddddddddd"
        )

        success.sessions.forEachIndexed { index, session ->
            assertEquals(expectedUrls[index], session.joinUrl)
            assertTrue(
                "Expected title '${session.title}' to contain '${expectedTitleFragments[index]}'",
                session.title.contains(expectedTitleFragments[index])
            )
            assertTrue(session.sourceDateLabel.contains("6 دی") || session.sourceDateLabel.contains("۶ دی"))

            val cal = Calendar.getInstance(PersianTextUtils.TEHRAN_TIME_ZONE).apply {
                timeInMillis = session.startTimeMillis
            }
            assertEquals(2026, cal.get(Calendar.YEAR))
            assertEquals(Calendar.DECEMBER, cal.get(Calendar.MONTH))
            assertEquals(27, cal.get(Calendar.DAY_OF_MONTH))
            assertEquals(Calendar.SUNDAY, cal.get(Calendar.DAY_OF_WEEK))
            assertEquals(expectedHours[index], cal.get(Calendar.HOUR_OF_DAY))
            assertEquals(0, cal.get(Calendar.MINUTE))

            // End time is NOT given by UI LMS HTML -> MUST remain unknown (0L), NEVER fabricated!
            assertEquals(0L, session.endTimeMillis)
        }

        assertEquals("ورزش 1 برادران 11-جلسه 15", success.sessions[1].title)
    }

    @Test
    fun `rejects wp_init menu links when calendar only has empty days`() {
        val html = """
            <html dir="rtl">
              <head><title>تقویم</title></head>
              <body>
                <nav>
                  <a class="wp_init" href="/logout">خروج</a>
                  <a class="wp_init" href="/pages/notices/">اطلاعیه ها</a>
                  <a class="wp_init" href="/pages/help/">راهنمای سامانه</a>
                </nav>
                <div>
                  <h3>شنبه - 5 دی ماه 1405</h3>
                  <p>هیچ رخداد آنلاینی در این روز یافت نشد</p>
                </div>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(html)
        assertTrue(result is CalendarParseResult.Success)
        val success = result as CalendarParseResult.Success
        assertEquals("ui-lms-empty-calendar", success.strategyUsed)
        assertTrue("Menu links must NOT be parsed as classes: ${success.sessions}", success.sessions.isEmpty())
    }

    @Test
    fun `rejects joinfuture link without preceding valid Jalali day header`() {
        val html = """
            <html dir="rtl">
              <body>
                <header><a href="/logout">خروج</a></header>
                <main>
                  <div class="dattime">
                    <a class="wp_init" href="/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa">
                      «اندیشه اسلامی 1-جلسه 12 » شروع از ساعت 08:00 در کلاس اندیشه اسلامی 1
                    </a>
                  </div>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(html)
        assertTrue("Expected ParseError without day header, got $result", result is CalendarParseResult.ParseError)
    }

    @Test
    fun `rejects joinfuture link without exact session text format`() {
        val html = """
            <html dir="rtl">
              <body>
                <header><a href="/logout">خروج</a></header>
                <main>
                  <h4>یک‌شنبه - 6 دی ماه 1405</h4>
                  <a class="wp_init" href="/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa">اطلاعیه ها</a>
                  <a class="wp_init" href="/jaam/joinfuture/2222222222222222bbbbbbbbbbbbbbbb">لینک ورود به کلاس</a>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(html)
        assertTrue("Expected ParseError for invalid link text, got $result", result is CalendarParseResult.ParseError)
    }

    @Test
    fun `rejects non-UI fallback HTML table JSON and heuristic links`() {
        val tableHtml = """
            <html><body>
              <a href="/logout">خروج</a>
              <table><tbody>
                <tr class="calendar-event">
                  <td class="date">۱۴۰۵/۱۰/۰۴</td>
                  <td class="event-title">الگوریتم</td>
                  <td>۰۹:۰۰ تا ۱۰:۳۰</td>
                  <td><a href="https://vc.ui.ac.ir/bigbluebutton/room-algo">ورود به کلاس</a></td>
                </tr>
              </tbody></table>
            </body></html>
        """.trimIndent()
        assertTrue(LmsCalendarParser().parse(tableHtml) is CalendarParseResult.ParseError)

        val jsonHtml = """
            <html><body>
              <a href="/logout">خروج</a>
              <script>
                var events = [{"title":"مهندسی","start":"2026-12-26T14:00:00","url":"https:\/\/vc.ui.ac.ir\/bbb\/se"}];
              </script>
            </body></html>
        """.trimIndent()
        assertTrue(LmsCalendarParser().parse(jsonHtml) is CalendarParseResult.ParseError)

        val heuristicHtml = """
            <html><body>
              <a href="/logout">خروج</a>
              <div>کلاس هوش مصنوعی ساعت 11:00 - 12:30
                <a href="/mod/bigbluebuttonbn/view.php?id=77">ورود به کلاس</a>
              </div>
            </body></html>
        """.trimIndent()
        assertTrue(LmsCalendarParser().parse(heuristicHtml) is CalendarParseResult.ParseError)
    }

    @Test
    fun `parses logged-in empty calendar with only empty day notices as Success empty list`() {
        val html = """
            <html dir="rtl">
              <head><title>تقویم</title></head>
              <body>
                <nav><a href="/logout">خروج</a></nav>
                <div>
                  <h3>یک‌شنبه - 6 دی ماه 1405</h3>
                  <p>هیچ رخداد آنلاینی در این روز یافت نشد</p>
                </div>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(html)
        assertTrue(result is CalendarParseResult.Success)
        val success = result as CalendarParseResult.Success
        assertEquals("ui-lms-empty-calendar", success.strategyUsed)
        assertTrue(success.sessions.isEmpty())
        assertEquals(1, success.emptyDaysFound)
    }

    @Test
    fun `detects logged-out empty calendar shell as SessionExpired`() {
        val html = """
            <html>
              <head><title>تقویم</title></head>
              <body>
                <div class="container"><p>برنامه‌ای نمایش داده نشد</p></div>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser().parse(html)
        assertTrue("Expected SessionExpired for logged-out empty calendar shell", result is CalendarParseResult.SessionExpired)
    }

    @Test
    fun `returns clear parse error when logged-in page has unparseable content`() {
        val html = """
            <html dir="rtl">
              <head><title>ساختار جدید</title></head>
              <body>
                <header><a href="/logout">خروج از حساب</a></header>
                <main><p>محتوای غیرمنتظره در تقویم که شامل هیچ سربرگ روز یا لینک کلاسی نیست.</p></main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser().parse(html)
        assertTrue("Expected ParseError but got $result", result is CalendarParseResult.ParseError)
        val err = result as CalendarParseResult.ParseError
        assertTrue(err.diagnosticSummary.contains("wp_init"))
        assertTrue(err.diagnosticSummary.contains("joinfuture"))
    }

    @Test
    fun `detects session expiry login page`() {
        val html = """
            <html>
              <head><title>ورود به سامانه</title></head>
              <body>
                <form action="/login/index.php" method="post">
                  <input type="text" name="username" />
                  <input type="password" name="password" />
                </form>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser().parse(html)
        assertTrue(result is CalendarParseResult.SessionExpired)
    }

    @Test
    fun `detects 404 not found LMS pages honestly`() {
        assertTrue(LmsUrlPolicy.looksLikeNotFoundText("صفحه مورد نظر یافت نشد"))
        assertTrue(LmsUrlPolicy.looksLikeNotFoundText("خطا - 404 Not Found"))
        assertFalse(LmsUrlPolicy.looksLikeNotFoundText("خوش آمدید باقی - علی به داشبورد LMS"))
        assertEquals("https://lms3.ui.ac.ir/jaam/testroom", LmsUrlPolicy.OFFICIAL_TEST_ROOM_URL)
    }

    @Test
    fun `diagnostic snapshot formats clearly without sensitive data`() {
        val snap = DiagnosticSnapshot(
            timestampMillis = fixedNowMillis,
            stageFa = "دریافت تقویم",
            loginResultFa = "موفق (خودکار)",
            userDisplayName = "باقی - علی",
            extractedCount = 4,
            dayHeadersCount = 3,
            emptyDaysCount = 2,
            entryUrls = listOf("https://lms3.ui.ac.ir/jaam/testroom")
        )
        val text = snap.buildCopyableText()
        assertTrue(text.contains("دریافت تقویم"))
        assertTrue(text.contains("موفق (خودکار)"))
        assertTrue(text.contains("باقی - علی"))
        assertTrue(text.contains("4"))
        assertTrue(text.contains("https://lms3.ui.ac.ir/jaam/testroom"))
        assertFalse(text.contains("Cookie", ignoreCase = true))
        assertFalse(text.contains("password", ignoreCase = true))
    }

    @Test
    fun `parses Persian named-month day headers with and without ZWNJ`() {
        val d1 = JalaliDateConverter.parseJalaliHeaderDate("یک‌شنبه - 6 دی ماه 1405")
        assertNotNull(d1)
        assertEquals(1405, d1?.year)
        assertEquals(10, d1?.month)
        assertEquals(6, d1?.day)

        val d2 = JalaliDateConverter.parseJalaliHeaderDate("سه شنبه - ۷ دی ۱۴۰۵")
        assertNotNull(d2)
        assertEquals(1405, d2?.year)
        assertEquals(10, d2?.month)
        assertEquals(7, d2?.day)
    }

    @Test
    fun `jalali roundtrip conversion is accurate`() {
        val g = JalaliDateConverter.jalaliToGregorian(1405, 1, 1)
        val back = JalaliDateConverter.gregorianToJalali(g.year, g.month, g.day)
        assertEquals(1405, back.year)
        assertEquals(1, back.month)
        assertEquals(1, back.day)

        val g6Dey = JalaliDateConverter.jalaliToGregorian(1405, 10, 6)
        assertEquals(2026, g6Dey.year)
        assertEquals(12, g6Dey.month)
        assertEquals(27, g6Dey.day)
    }

    @Test
    fun `extracts Sunday 6 Dey sessions with absolute href, relative href, Arabic chars, ZWNJ, bidi marks, and Persian-Arabic digits while rejecting menus`() {
        val html = """
            <!DOCTYPE html>
            <html lang="fa" dir="rtl">
              <head><title>تقویم کلاس‌های آنلاین</title></head>
              <body>
                <header>
                  <nav>
                    <a class="wp_init" href="/logout">خروج</a>
                    <a class="wp_init" href="/pages/notices/">اطلاعیه ها</a>
                    <a class="wp_init" href="/pages/help/">راهنمای سامانه</a>
                  </nav>
                </header>
                <main>
                  <h4>یک‌شنبه - ۶ دیماه ۱۴۰۵</h4>
                  <!-- Absolute HTTPS href + Persian digits + Arabic kaf/yeh + ZWNJ -->
                  <div class="dattime">
                    <a class="wp_init" href="https://lms3.ui.ac.ir/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa">
                      &#x200F;«اندیشه اسلامی ۱ - جلسه ۱۲» شروع از ساعت ۰۸:۰۰ در&#x200C;كلاس اندیشه اسلامی ۱&#x200E;
                    </a>
                  </div>
                  <!-- Relative href without leading slash + Arabic-Indic digits + Arabic yeh -->
                  <div class="dattime">
                    <a class="wp_init" href="jaam/joinfuture/2222222222222222bbbbbbbbbbbbbbbb">
                      «ورزش ١ برادران ١١-جلسه ١٥ »   شروع   از ساعت: ١٠٫٠٠ در كلاس ورزش ١
                    </a>
                  </div>
                  <!-- Extra spaces, BOM, keeps «آ» in display title -->
                  <div class="dattime">
                    <a class="wp_init" href="/jaam/joinfuture/3333333333333333cccccccccccccccc">
                      &#xFEFF;« آزمایشگاه مبانی برق - جلسه 8 » شروع از ساعت 14:00 در کلاس: آزمایشگاه برق
                    </a>
                  </div>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(html)
        assertTrue("Expected Success but got $result", result is CalendarParseResult.Success)
        val success = result as CalendarParseResult.Success
        assertEquals(3, success.sessions.size)
        assertEquals(0, success.diagnostics.rejectedInvalidHrefCount)
        assertEquals(0, success.diagnostics.rejectedInvalidTextCount)
        assertEquals(0, success.diagnostics.rejectedNoDayHeaderCount)

        // Ensure menu noise stayed out
        success.sessions.forEach { s ->
            assertFalse(s.title.contains("خروج"))
            assertFalse(s.title.contains("اطلاعیه"))
            assertFalse(s.title.contains("راهنما"))
            assertEquals(0L, s.endTimeMillis)
        }

        // Ensure absolute URLs resolved cleanly to lms3.ui.ac.ir/jaam/joinfuture/<32hex>
        assertEquals(
            "https://lms3.ui.ac.ir/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa",
            success.sessions[0].joinUrl
        )
        assertEquals(
            "https://lms3.ui.ac.ir/jaam/joinfuture/2222222222222222bbbbbbbbbbbbbbbb",
            success.sessions[1].joinUrl
        )
        assertEquals(
            "https://lms3.ui.ac.ir/jaam/joinfuture/3333333333333333cccccccccccccccc",
            success.sessions[2].joinUrl
        )

        // Preserve «آ» in «آزمایشگاه»
        assertTrue("Expected «آ» preserved in title: ${success.sessions[2].title}", success.sessions[2].title.startsWith("آزمایشگاه"))

        // Verify Sunday 6 Dey 1405 (2026-12-27) hours 08:00, 10:00, 14:00 Tehran
        val hours = success.sessions.map { s ->
            Calendar.getInstance(PersianTextUtils.TEHRAN_TIME_ZONE).apply { timeInMillis = s.startTimeMillis }
                .get(Calendar.HOUR_OF_DAY)
        }
        assertEquals(listOf(8, 10, 14), hours)
    }

    @Test
    fun `never reports empty calendar when 10 day headers and 6 empty days leave 4 unparsed non-empty days`() {
        val html = buildString {
            append("""<html dir="rtl"><body><header><a href="/logout">خروج</a></header><main>""")
            for (d in 1..6) {
                append("""<div><h4>شنبه - $d دی ماه 1405</h4><p>هیچ رخداد آنلاینی در این روز یافت نشد</p></div>""")
            }
            for (d in 7..10) {
                append("""<div><h4>یک‌شنبه - $d دی ماه 1405</h4><div class="event"><a href="/jaam/custom/$d">رویداد با ساختار جدید $d</a></div></div>""")
            }
            append("""</main></body></html>""")
        }

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(html)
        assertTrue("Must return honest ParseError, NOT empty Success: $result", result is CalendarParseResult.ParseError)
        val err = result as CalendarParseResult.ParseError
        assertEquals("تقویم خوانده شد ولی جلسات شناخته نشدند.", err.messageFa)
        assertTrue(err.hasNonEmptyDays)
        assertEquals(10, err.diagnostics.dayHeadersCount)
        assertEquals(6, err.diagnostics.emptyDaysCount)
        assertEquals(4, err.diagnostics.totalLinksCount)
        assertTrue(err.diagnostics.firstRejectedSample.isNotBlank())
    }

    @Test
    fun `records exact rejection reasons and sanitizes first rejected sample in diagnostics`() {
        val html = """
            <html dir="rtl">
              <body>
                <header><a href="/logout">خروج</a></header>
                <main>
                  <!-- Before any day header: rejected for missing day header -->
                  <a href="/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa">«درس بدون روز-جلسه 1» شروع از ساعت 08:00 در کلاس 1</a>
                  <h4>یک‌شنبه - 6 دی ماه 1405</h4>
                  <!-- Invalid href (short hex) with matching session text -->
                  <a href="/jaam/joinfuture/short123">«درس با لینک ناقص-جلسه 2» شروع از ساعت 10:00 در کلاس 2</a>
                  <!-- Valid href with invalid text containing email & student ID -->
                  <a href="/jaam/joinfuture/2222222222222222bbbbbbbbbbbbbbbb">جلسه تست student@ui.ac.ir کد 9912345678</a>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(html)
        assertTrue(result is CalendarParseResult.ParseError)
        val err = result as CalendarParseResult.ParseError
        val d = err.diagnostics
        assertEquals(3, d.totalLinksCount)
        assertEquals(3, d.joinFutureHrefCount)
        assertEquals(2, d.sessionTextPatternCount)
        assertEquals(1, d.rejectedInvalidHrefCount)
        assertEquals(1, d.rejectedInvalidTextCount)
        assertEquals(1, d.rejectedNoDayHeaderCount)
        assertTrue(d.firstRejectedSample.isNotBlank())

        val sanitized = LmsCalendarParser().sanitizeRejectedSample("ارسال به student@ui.ac.ir کد 9912345678 توکن 1111111111111111aaaaaaaaaaaaaaaa")
        assertFalse(sanitized.contains("student@ui.ac.ir"))
        assertFalse(sanitized.contains("9912345678"))
        assertFalse(sanitized.contains("1111111111111111"))

        val report = DiagnosticSnapshot(
            timestampMillis = fixedNowMillis,
            stageFa = "دریافت تقویم",
            loginResultFa = "نشست فعال",
            extractedCount = 0,
            dayHeadersCount = d.dayHeadersCount,
            emptyDaysCount = d.emptyDaysCount,
            totalLinksCount = d.totalLinksCount,
            joinFutureHrefCount = d.joinFutureHrefCount,
            sessionTextPatternCount = d.sessionTextPatternCount,
            rejectedInvalidHrefCount = d.rejectedInvalidHrefCount,
            rejectedInvalidTextCount = d.rejectedInvalidTextCount,
            rejectedNoDayHeaderCount = d.rejectedNoDayHeaderCount,
            firstRejectedSample = d.firstRejectedSample
        ).buildCopyableText()

        assertTrue(report.contains("کل لینک‌ها: 3"))
        assertTrue(report.contains("href joinfuture: 3"))
        assertTrue(report.contains("متن هم‌قالب جلسه: 2"))
        assertTrue(report.contains("ردشده (href نامعتبر): 1"))
        assertTrue(report.contains("ردشده (متن نامعتبر): 1"))
        assertTrue(report.contains("ردشده (بدون سربرگ روز): 1"))
        assertTrue(report.contains("اولین نمونه ردشده:"))
    }

    @Test
    fun `parses exact 4 live UI LMS Sunday sessions without opening guillemet, uppercase hex, dattime and dattimeopacity, while rejecting testroom and menus`() {
        val liveHtml = """
            <!DOCTYPE html>
            <html lang="fa" dir="rtl">
              <head><title>تقویم کلاس‌های آنلاین</title></head>
              <body>
                <header>
                  <nav>
                    <a class="wp_init" href="/logout">خروج</a>
                    <a class="wp_init" href="/pages/notices/">اطلاعیه ها</a>
                    <a class="wp_init" href="/pages/help/">راهنمای سامانه</a>
                    <a class="wp_init" href="/pages/support/">پشتیبانی</a>
                  </nav>
                </header>
                <main>
                  <div class="day-section">
                    <h4>شنبه - 5 دی ماه 1405</h4>
                    <p>هیچ رخداد آنلاینی در این روز یافت نشد</p>
                  </div>
                  <div class="day-section">
                    <h4>یک‌شنبه - 6 دی ماه 1405</h4>
                    <div class="dattime">
                      <a class="wp_init" href="../jaam/testroom">جلسه تست برگزاری</a>
                    </div>
                    <div class="dattime">
                      <a class="wp_init" href="/jaam/joinfuture/1111111111111111AAAAAAAAAAAAAAAA">
                        اندیشه اسلامی 2 06-جلسه 15 » شروع از ساعت 08:00 در کلاس اندیشه اسلامی 2 06
                      </a>
                    </div>
                    <div class="dattime">
                      <a class="wp_init" href="/jaam/joinfuture/2222222222222222BBBBBBBBBBBBBBBB">
                        ورزش 1 برادران 11-جلسه 15 » شروع از ساعت 10:00 در کلاس ورزش 1 برادران 11
                      </a>
                    </div>
                    <div class="dattimeopacity">
                      <a class="wp_init" href="/jaam/joinfuture/3333333333333333CCCCCCCCCCCCCCCC">
                        آزمایشگاه مبانی مهندسی ژنتیک 02-جلسه 15 » شروع از ساعت 14:00 در کلاس آزمایشگاه مبانی مهندسی ژنتیک 02
                      </a>
                    </div>
                    <div class="dattimeopacity">
                      <a class="wp_init" href="/jaam/joinfuture/4444444444444444DDDDDDDDDDDDDDDD">
                        زیست فناوری محیطی 01-جلسه 15 » شروع از ساعت 16:00 در کلاس زیست فناوری محیطی 01
                      </a>
                    </div>
                  </div>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(liveHtml)
        assertTrue("Expected Success but got $result", result is CalendarParseResult.Success)
        val success = result as CalendarParseResult.Success
        assertEquals("ui-lms-jaam-strict", success.strategyUsed)
        assertEquals(4, success.sessions.size)
        assertEquals(0, success.diagnostics.rejectedInvalidHrefCount)
        assertEquals(0, success.diagnostics.rejectedInvalidTextCount)
        assertEquals(0, success.diagnostics.rejectedNoDayHeaderCount)

        val expectedTitles = listOf(
            "اندیشه اسلامی 2 06-جلسه 15",
            "ورزش 1 برادران 11-جلسه 15",
            "آزمایشگاه مبانی مهندسی ژنتیک 02-جلسه 15",
            "زیست فناوری محیطی 01-جلسه 15"
        )
        val expectedUrls = listOf(
            "https://lms3.ui.ac.ir/jaam/joinfuture/1111111111111111AAAAAAAAAAAAAAAA",
            "https://lms3.ui.ac.ir/jaam/joinfuture/2222222222222222BBBBBBBBBBBBBBBB",
            "https://lms3.ui.ac.ir/jaam/joinfuture/3333333333333333CCCCCCCCCCCCCCCC",
            "https://lms3.ui.ac.ir/jaam/joinfuture/4444444444444444DDDDDDDDDDDDDDDD"
        )
        val expectedHours = listOf(8, 10, 14, 16)

        success.sessions.forEachIndexed { idx, s ->
            assertEquals(expectedTitles[idx], s.title)
            assertEquals(expectedUrls[idx], s.joinUrl)
            assertEquals(0L, s.endTimeMillis)
            assertFalse(s.joinUrl.contains("testroom", ignoreCase = true))
            assertFalse(s.title.contains("جلسه تست"))
            assertFalse(s.title.contains("خروج"))
            assertFalse(s.title.contains("اطلاعیه"))
            assertFalse(s.title.contains("راهنما"))
            assertFalse(s.title.contains("پشتیبانی"))

            val cal = Calendar.getInstance(PersianTextUtils.TEHRAN_TIME_ZONE).apply {
                timeInMillis = s.startTimeMillis
            }
            assertEquals(Calendar.SUNDAY, cal.get(Calendar.DAY_OF_WEEK))
            assertEquals(2026, cal.get(Calendar.YEAR))
            assertEquals(Calendar.DECEMBER, cal.get(Calendar.MONTH))
            assertEquals(27, cal.get(Calendar.DAY_OF_MONTH))
            assertEquals(expectedHours[idx], cal.get(Calendar.HOUR_OF_DAY))
            assertEquals(0, cal.get(Calendar.MINUTE))
        }
    }

    @Test
    fun `parses 13 live UI LMS sessions across multiple days with dattime and dattimeopacity and upper-lower 32 hex`() {
        val html = buildString {
            append("""<!DOCTYPE html><html lang="fa" dir="rtl"><body>""")
            append("""<header><nav><a class="wp_init" href="/logout">خروج</a><a class="wp_init" href="/pages/help/">راهنمای سامانه</a></nav></header><main>""")
            append("""<div><h4>شنبه - 5 دی ماه 1405</h4><p>هیچ رخداد آنلاینی در این روز یافت نشد</p></div>""")

            val days = listOf(
                Triple("یک‌شنبه - 6 دی ماه 1405", "dattime", listOf(
                    Triple("اندیشه اسلامی 2 06-جلسه 15", "08:00", "A1B2C3D4E5F6071890ABCDEF12345601"),
                    Triple("ورزش 1 برادران 11-جلسه 15", "10:00", "a1b2c3d4e5f6071890abcdef12345602"),
                    Triple("آزمایشگاه مبانی مهندسی ژنتیک 02-جلسه 15", "14:00", "A1B2C3D4E5F6071890ABCDEF12345603"),
                    Triple("زیست فناوری محیطی 01-جلسه 15", "16:00", "a1b2c3d4e5f6071890abcdef12345604")
                )),
                Triple("دوشنبه - 7 دی ماه 1405", "dattime", listOf(
                    Triple("ژنتیک مولکولی 01-جلسه 12", "08:00", "B1B2C3D4E5F6071890ABCDEF12345605"),
                    Triple("زیست شناسی سلولی 02-جلسه 11", "10:00", "b1b2c3d4e5f6071890abcdef12345606"),
                    Triple("بیوشیمی ساختاری 03-جلسه 14", "13:30", "B1B2C3D4E5F6071890ABCDEF12345607")
                )),
                Triple("سه‌شنبه - 8 دی ماه 1405", "dattimeopacity", listOf(
                    Triple("میکروبیولوژی عمومی 01-جلسه 16", "09:00", "C1B2C3D4E5F6071890ABCDEF12345608"),
                    Triple("ایمنی شناسی 01-جلسه 10", "11:00", "c1b2c3d4e5f6071890abcdef12345609"),
                    Triple("زبان تخصصی 02-جلسه 9", "15:00", "C1B2C3D4E5F6071890ABCDEF1234560A")
                )),
                Triple("چهارشنبه - 9 دی ماه 1405", "dattimeopacity", listOf(
                    Triple("آمار زیستی 01-جلسه 13", "08:30", "D1B2C3D4E5F6071890ABCDEF1234560B"),
                    Triple("بافت شناسی 01-جلسه 12", "10:30", "d1b2c3d4e5f6071890abcdef1234560C"),
                    Triple("فیزیولوژی جانوری 01-جلسه 15", "14:00", "D1B2C3D4E5F6071890ABCDEF1234560D")
                ))
            )

            for ((header, wrapperClass, items) in days) {
                append("""<div class="day-section"><h4>$header</h4>""")
                append("""<div class="dattime"><a class="wp_init" href="../jaam/testroom">جلسه تست برگزاری</a></div>""")
                for ((title, time, hex) in items) {
                    append("""<div class="$wrapperClass"><a class="wp_init" href="/jaam/joinfuture/$hex">$title » شروع از ساعت $time در کلاس $title</a></div>""")
                }
                append("""</div>""")
            }
            append("""</main></body></html>""")
        }

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(html)
        assertTrue("Expected Success but got $result", result is CalendarParseResult.Success)
        val success = result as CalendarParseResult.Success
        assertEquals(13, success.sessions.size)
        assertEquals(5, success.dayHeadersFound)
        assertEquals(1, success.emptyDaysFound)
        assertEquals(0, success.diagnostics.rejectedInvalidHrefCount)
        assertEquals(0, success.diagnostics.rejectedInvalidTextCount)
        assertEquals(0, success.diagnostics.rejectedNoDayHeaderCount)
        success.sessions.forEach { s ->
            assertEquals(0L, s.endTimeMillis)
            assertTrue(s.joinUrl.startsWith("https://lms3.ui.ac.ir/jaam/joinfuture/"))
            assertFalse(s.joinUrl.contains("testroom", ignoreCase = true))
        }
    }

    @Test
    fun `parses both joinfuture and joinfast with uppercase and lowercase hex and preserves verbatim href`() {
        val upperHex = "A1B2C3D4E5F6071890ABCDEF12345601"
        val lowerHex = "b1b2c3d4e5f6071890abcdef12345602"
        val mixedHex = "C1b2C3d4E5f6071890AbCdEf12345603"
        val html = """
            <!DOCTYPE html>
            <html lang="fa" dir="rtl">
              <body>
                <header><a href="/logout">خروج</a></header>
                <main>
                  <div class="day-section">
                    <h4>یک‌شنبه - 6 دی ماه 1405</h4>
                    <div class="dattime">
                      <a href="/jaam/joinfuture/$upperHex">
                        اندیشه اسلامی 2 06-جلسه 15 » شروع از ساعت 08:00 در کلاس اندیشه اسلامی 2 06
                      </a>
                    </div>
                    <div class="dattime">
                      <a href="/jaam/joinfast/$lowerHex/45678">
                        ورزش 1 برادران 11-جلسه 15 » شروع از ساعت 10:00 در کلاس ورزش 1 برادران 11
                      </a>
                    </div>
                    <div class="dattime">
                      <a href="jaam/joinfast/$mixedHex/99">
                        آزمایشگاه برق 01-جلسه 8 » شروع از ساعت 14:00 در کلاس آزمایشگاه برق 01
                      </a>
                    </div>
                  </div>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(html)
        assertTrue("Expected Success but got $result", result is CalendarParseResult.Success)
        val sessions = (result as CalendarParseResult.Success).sessions
        assertEquals(3, sessions.size)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfuture/$upperHex", sessions[0].joinUrl)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$lowerHex/45678", sessions[1].joinUrl)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$mixedHex/99", sessions[2].joinUrl)
        assertEquals(
            LmsCalendarParser.stableSessionIdFromHex(upperHex.lowercase()),
            sessions[0].id
        )
        assertEquals(
            LmsCalendarParser.stableSessionIdFromHex(lowerHex.lowercase()),
            sessions[1].id
        )
        assertEquals(
            LmsCalendarParser.stableSessionIdFromHex(mixedHex.lowercase()),
            sessions[2].id
        )
    }

    @Test
    fun `keeps session id identical when link changes from joinfuture to joinfast or trailing number or hex case changes`() {
        val hexUpper = "1234567890ABCDEF1234567890ABCDEF"
        val hexLower = hexUpper.lowercase()

        fun htmlFor(href: String, hour: String) = """
            <html dir="rtl"><body>
              <header><a href="/logout">خروج</a></header>
              <main>
                <h4>یک‌شنبه - 6 دی ماه 1405</h4>
                <div class="dattime">
                  <a href="$href">الگوریتم 01-جلسه 12 » شروع از ساعت $hour در کلاس الگوریتم 01</a>
                </div>
              </main>
            </body></html>
        """.trimIndent()

        val parser = LmsCalendarParser(nowProvider = { fixedNowMillis })
        val s1 = (parser.parse(htmlFor("/jaam/joinfuture/$hexUpper", "08:00")) as CalendarParseResult.Success).sessions.single()
        val s2 = (parser.parse(htmlFor("/jaam/joinfuture/$hexLower", "09:00")) as CalendarParseResult.Success).sessions.single()
        val s3 = (parser.parse(htmlFor("/jaam/joinfast/$hexUpper/101", "08:00")) as CalendarParseResult.Success).sessions.single()
        val s4 = (parser.parse(htmlFor("/jaam/joinfast/$hexLower/99999", "10:30")) as CalendarParseResult.Success).sessions.single()

        assertEquals(s1.id, s2.id)
        assertEquals(s1.id, s3.id)
        assertEquals(s1.id, s4.id)
        // Verbatim href preserved for every variant
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfuture/$hexUpper", s1.joinUrl)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfuture/$hexLower", s2.joinUrl)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$hexUpper/101", s3.joinUrl)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/99999", s4.joinUrl)
    }

    @Test
    fun `deduplicates by normalized hex replaces joinfuture with latest joinfast and never downgrades`() {
        val hexLower = "abcdef0123456789abcdef0123456789"
        val hexUpper = hexLower.uppercase()
        val html = """
            <html dir="rtl"><body>
              <header><a href="/logout">خروج</a></header>
              <main>
                <h4>یک‌شنبه - 6 دی ماه 1405</h4>
                <div class="dattime">
                  <a href="/jaam/joinfuture/$hexUpper">ریاضی عمومی 01-جلسه 5 » شروع از ساعت 08:00 در کلاس ریاضی عمومی 01</a>
                </div>
                <div class="dattime">
                  <a href="/jaam/joinfast/$hexLower/111">ریاضی عمومی 01-جلسه 5 » شروع از ساعت 08:00 در کلاس ریاضی عمومی 01</a>
                </div>
                <div class="dattime">
                  <a href="/jaam/joinfast/$hexUpper/222">ریاضی عمومی 01-جلسه 5 » شروع از ساعت 08:00 در کلاس ریاضی عمومی 01</a>
                </div>
                <div class="dattime">
                  <a href="/jaam/joinfuture/$hexLower">ریاضی عمومی 01-جلسه 5 » شروع از ساعت 08:00 در کلاس ریاضی عمومی 01</a>
                </div>
              </main>
            </body></html>
        """.trimIndent()

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(html)
        assertTrue(result is CalendarParseResult.Success)
        val sessions = (result as CalendarParseResult.Success).sessions
        assertEquals(1, sessions.size)
        assertEquals(LmsCalendarParser.stableSessionIdFromHex(hexLower), sessions[0].id)
        // Latest joinfast wins and keeps exact href verbatim (not downgraded by later joinfuture)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$hexUpper/222", sessions[0].joinUrl)
    }

    @Test
    fun `rejects testroom menu links and malformed joinfast links while recognizing nested joinfast in empty day check`() {
        val hex = "deadbeef01234567deadbeef01234567"
        val html = """
            <html dir="rtl"><body>
              <header>
                <nav>
                  <a href="/logout">خروج</a>
                  <a href="/jaam/joinfast/$hex/1">اندیشه اسلامی 1-جلسه 1 » شروع از ساعت 08:00 در کلاس 1</a>
                </nav>
              </header>
              <main>
                <div class="day-section">
                  <h4>یک‌شنبه - 6 دی ماه 1405</h4>
                  <!-- Container holding nested joinfast link must NOT be counted as an empty day even if it includes empty-day wording -->
                  <div class="wrapper">هیچ رخداد آنلاینی در این روز یافت نشد <a href="/jaam/joinfast/$hex/77">الگوریتم 01-جلسه 12 » شروع از ساعت 10:00 در کلاس الگوریتم 01</a></div>
                  <a href="/jaam/testroom">جلسه تست برگزاری</a>
                  <a href="../jaam/testroom">جلسه تست</a>
                  <a href="/jaam/joinfast/$hex/88">جلسه تست برگزاری</a>
                  <a href="/jaam/joinfast/short123/99">«کلاس ناقص-جلسه 2» شروع از ساعت 12:00 در کلاس 2</a>
                  <a href="/jaam/joinfast/$hex/notdigits">«کلاس پسوند بد-جلسه 3» شروع از ساعت 13:00 در کلاس 3</a>
                  <a href="/jaam/joinfuture/$hex/55">«کلاس پسوند اضافه-جلسه 4» شروع از ساعت 14:00 در کلاس 4</a>
                </div>
              </main>
            </body></html>
        """.trimIndent()

        val result = LmsCalendarParser(nowProvider = { fixedNowMillis }).parse(html)
        assertTrue("Expected Success but got $result", result is CalendarParseResult.Success)
        val success = result as CalendarParseResult.Success
        assertEquals(0, success.emptyDaysFound)
        assertEquals(1, success.sessions.size)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$hex/77", success.sessions[0].joinUrl)
        assertFalse(success.sessions[0].title.contains("جلسه تست"))
        assertFalse(success.sessions[0].title.contains("خروج"))
    }
}
