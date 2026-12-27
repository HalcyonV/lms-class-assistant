package com.example

import com.example.domain.JalaliDateConverter
import com.example.domain.LmsCalendarParser
import com.example.domain.LmsNodeRoomsParser
import com.example.domain.LmsUrlPolicy
import com.example.domain.NodeRoomSessionState
import com.example.domain.NodeRoomsParseResult
import com.example.domain.PersianTextUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class LmsNodeRoomsParserTest {

    private fun tehranCalendar(millis: Long): Calendar =
        Calendar.getInstance(PersianTextUtils.TEHRAN_TIME_ZONE).apply {
            timeInMillis = millis
        }

    @Test
    fun `parses exact sample format with Persian digits 2-digit year start and end times and live status`() {
        val sample = "نام درس گروه-جلسه ۱۵ ۰۶ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ زمان برگزاری"
        val html = """
            <!DOCTYPE html>
            <html lang="fa" dir="rtl">
              <head><title>جلسات آنلاین</title></head>
              <body>
                <header><a href="/logout">خروج</a></header>
                <main>
                  <div class="room-item">$sample</div>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsNodeRoomsParser().parse(html)
        assertTrue("Expected Success but got $result", result is NodeRoomsParseResult.Success)
        val success = result as NodeRoomsParseResult.Success
        assertEquals(1, success.regularSessions.size)
        assertTrue(success.supplementarySessions.isEmpty())

        val session = success.regularSessions.single()
        assertEquals("نام درس", session.courseName)
        assertEquals("گروه", session.groupCode)
        assertEquals(15, session.sessionNumber)
        assertEquals("نام درس گروه-جلسه 15", session.title)
        assertEquals(1405, session.jalaliDate.year)
        assertEquals(10, session.jalaliDate.month)
        assertEquals(6, session.jalaliDate.day)
        assertEquals("14:00", session.startTimeText)
        assertEquals("16:00", session.endTimeText)
        assertEquals(NodeRoomSessionState.LIVE_NOW, session.state)
        assertTrue(session.state.isLive)
        assertEquals("زمان برگزاری", session.rawStateText)
        assertFalse(session.isSupplementary)
        assertNull(session.joinUrl)

        val startCal = tehranCalendar(session.startTimeMillis)
        assertEquals(2026, startCal.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, startCal.get(Calendar.MONTH))
        assertEquals(27, startCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(14, startCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, startCal.get(Calendar.MINUTE))

        val endCal = tehranCalendar(session.endTimeMillis)
        assertEquals(2026, endCal.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, endCal.get(Calendar.MONTH))
        assertEquals(27, endCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(16, endCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, endCal.get(Calendar.MINUTE))

        // Literal non-numeric placeholder "جلسه N" must not crash
        val literalPlaceholder = LmsNodeRoomsParser().parseSessionText(
            "نام درس گروه-جلسه N ۰۶ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ زمان برگزاری"
        )
        assertNull(literalPlaceholder)
    }

    @Test
    fun `parses all three official statuses accurately`() {
        val html = """
            <html lang="fa" dir="rtl">
              <body>
                <header><a href="/logout">خروج</a></header>
                <main>
                  <div class="room-item">ریاضی عمومی ۰۱-جلسه ۱ ۰۵ دی ۰۵ ساعت ۰۸:۰۰ - ۱۰:۰۰ برگزار نشده</div>
                  <div class="room-item">ریاضی عمومی ۰۱-جلسه ۲ ۰۶ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ زمان برگزاری</div>
                  <div class="room-item">ریاضی عمومی ۰۱-جلسه ۳ ۰۷ دی ۰۵ ساعت ۱۰:۰۰ - ۱۲:۰۰ فرانرسیده</div>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsNodeRoomsParser().parse(html) as NodeRoomsParseResult.Success
        assertEquals(3, result.regularSessions.size)

        val notHeld = result.regularSessions[0]
        assertEquals(NodeRoomSessionState.NOT_HELD, notHeld.state)
        assertEquals("برگزار نشده", notHeld.state.labelFa)
        assertFalse(notHeld.state.isLive)

        val live = result.regularSessions[1]
        assertEquals(NodeRoomSessionState.LIVE_NOW, live.state)
        assertEquals("زمان برگزاری", live.state.labelFa)
        assertTrue(live.state.isLive)

        val upcoming = result.regularSessions[2]
        assertEquals(NodeRoomSessionState.UPCOMING, upcoming.state)
        assertEquals("فرانرسیده", upcoming.state.labelFa)
        assertFalse(upcoming.state.isLive)
    }

    @Test
    fun `treats unknown statuses as neutral UNKNOWN without crashing or marking live`() {
        val unknownSamples = listOf(
            "نام درس گروه-جلسه ۱ ۰۶ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ وضعیت نامشخص جدید",
            "نام درس گروه-جلسه ۲ ۰۶ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ در حال بررسی فنی",
            "نام درس گروه-جلسه ۳ ۰۶ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ عدم زمان برگزاری",
            "نام درس گروه-جلسه ۴ ۰۶ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ پایان زمان برگزاری",
            "نام درس گروه-جلسه ۵ ۰۶ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ ???",
            "نام درس گروه-جلسه ۶ ۰۶ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰"
        )

        val parser = LmsNodeRoomsParser()
        unknownSamples.forEachIndexed { idx, line ->
            val parsed = parser.parseSessionText(line)
            assertNotNull("Expected safe parse for sample $idx: $line", parsed)
            assertEquals("Expected UNKNOWN for sample $idx", NodeRoomSessionState.UNKNOWN, parsed!!.state)
            assertFalse("Unknown status MUST NEVER be live for sample $idx", parsed.state.isLive)
        }

        val html = "<html dir='rtl'><body><header><a href='/logout'>خروج</a></header><main>" +
            unknownSamples.joinToString("\n") { "<div class='room'>$it</div>" } +
            "</main></body></html>"
        val res = parser.parse(html) as NodeRoomsParseResult.Success
        assertEquals(unknownSamples.size, res.regularSessions.size)
        assertEquals(unknownSamples.size, res.diagnostics.unknownStateCount)
        assertTrue(res.allSessions.none { it.state.isLive })
    }

    @Test
    fun `parses supplementary section separately without losing mixing or duplicating sessions`() {
        val regHex = "1111111111111111AAAAAAAAAAAAAAAA"
        val suppHex1 = "2222222222222222BBBBBBBBBBBBBBBB"
        val suppHex2 = "3333333333333333cccccccccccccccc"
        val dupHexLower = "4444444444444444dddddddddddddddd"
        val dupHexUpper = dupHexLower.uppercase()

        val html = """
            <!DOCTYPE html>
            <html lang="fa" dir="rtl">
              <body>
                <header><a href="/logout">خروج</a></header>
                <main>
                  <section>
                    <h3>جلسات عادی</h3>
                    <div class="room">
                      <a href="/jaam/joinfuture/$regHex">
                        اندیشه اسلامی ۲ ۰۶-جلسه ۱۴ ۰۵ دی ۰۵ ساعت ۰۸:۰۰ - ۱۰:۰۰ برگزار نشده
                      </a>
                    </div>
                    <div class="room">
                      <a href="/jaam/joinfuture/$dupHexLower">
                        فیزیک پایه ۰۱-جلسه ۱۰ ۰۶ دی ۰۵ ساعت ۱۰:۰۰ - ۱۲:۰۰ زمان برگزاری
                      </a>
                    </div>
                  </section>
                  <section>
                    <h3>جلسات تکمیلی</h3>
                    <div class="room">
                      <a href="/jaam/joinfast/$suppHex1/101">
                        آزمایشگاه مبانی برق ۰۲-جلسه ۱۶ ۰۷ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ فرانرسیده
                      </a>
                    </div>
                    <div class="room">
                      <a href="/jaam/joinfuture/$suppHex2">
                        زیست فناوری محیطی ۰۱-جلسه ۱۷ ۰۸ دی ۰۵ ساعت ۱۶:۰۰ - ۱۸:۰۰ فرانرسیده
                      </a>
                    </div>
                    <!-- Duplicate normalized hex appearing in both sections: must NOT duplicate, latest joinfast wins -->
                    <div class="room">
                      <a href="/jaam/joinfast/$dupHexUpper/909">
                        فیزیک پایه ۰۱-جلسه ۱۰ ۰۶ دی ۰۵ ساعت ۱۰:۰۰ - ۱۲:۰۰ زمان برگزاری
                      </a>
                    </div>
                  </section>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsNodeRoomsParser().parse(html) as NodeRoomsParseResult.Success
        assertEquals(2, result.regularSessions.size)
        assertEquals(2, result.supplementarySessions.size)
        assertEquals(4, result.allSessions.size)
        assertEquals(1, result.diagnostics.duplicateMergedCount)

        assertTrue(result.regularSessions.all { !it.isSupplementary })
        assertTrue(result.supplementarySessions.all { it.isSupplementary })

        val mergedDup = result.regularSessions.first { it.normalizedHex == dupHexLower }
        assertEquals(LmsCalendarParser.stableSessionIdFromHex(dupHexLower), mergedDup.id)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$dupHexUpper/909", mergedDup.joinUrl)

        val suppIds = result.supplementarySessions.map { it.id }.toSet()
        assertTrue(LmsCalendarParser.stableSessionIdFromHex(suppHex1.lowercase()) in suppIds)
        assertTrue(LmsCalendarParser.stableSessionIdFromHex(suppHex2.lowercase()) in suppIds)
        assertEquals(result.allSessions.map { it.normalizedHex }.toSet().size, result.allSessions.size)
    }

    @Test
    fun `handles two-digit and four-digit Jalali years and rejects impossible dates`() {
        val parser = LmsNodeRoomsParser()

        val y05 = parser.parseSessionText("درس اول ۰۱-جلسه ۱ ۰۶ دی ۰۵ ساعت ۱۰:۰۰ - ۱۲:۰۰ فرانرسیده")
        assertNotNull(y05)
        assertEquals(1405, y05!!.jalaliDate.year)
        assertEquals(10, y05.jalaliDate.month)
        assertEquals(6, y05.jalaliDate.day)

        val y04 = parser.parseSessionText("درس دوم ۰۲-جلسه ۲ ۱ فروردین ۰۴ ساعت ۰۹:۰۰ - ۱۰:۳۰ برگزار نشده")
        assertNotNull(y04)
        assertEquals(1404, y04!!.jalaliDate.year)
        assertEquals(1, y04.jalaliDate.month)
        assertEquals(1, y04.jalaliDate.day)

        val y99 = parser.parseSessionText("درس سوم ۰۳-جلسه ۳ ۱۵ اسفند ۹۹ ساعت ۱۳:۰۰ - ۱۵:۰۰ برگزار نشده")
        assertNotNull(y99)
        assertEquals(1399, y99!!.jalaliDate.year)
        assertEquals(12, y99.jalaliDate.month)
        assertEquals(15, y99.jalaliDate.day)

        val y1405 = parser.parseSessionText("درس چهارم ۰۴-جلسه ۴ ۰۶ دی ۱۴۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ زمان برگزاری")
        assertNotNull(y1405)
        assertEquals(1405, y1405!!.jalaliDate.year)

        assertNull(parser.parseSessionText("درس بد ۰۱-جلسه ۱ ۳۱ دی ۰۵ ساعت ۱۰:۰۰ - ۱۲:۰۰ فرانرسیده"))
        assertNull(parser.parseSessionText("درس بد ۰۱-جلسه ۱ ۳۲ فروردین ۰۵ ساعت ۱۰:۰۰ - ۱۲:۰۰ فرانرسیده"))
        assertNull(parser.parseSessionText("درس بد ۰۱-جلسه ۱ ۰۶ دی ۰۵ ساعت ۲۵:۰۰ - ۲۶:۰۰ فرانرسیده"))
    }

    @Test
    fun `tolerates Persian Arabic-Indic and English digits Arabic chars ZWNJ and varied spacing`() {
        val parser = LmsNodeRoomsParser()

        val messy = "&#x200F;آزمايشگاه\u200Cبرق  ۰۲  –  جلسه  ١٢   ٦   دي  ماه  ٠٥   ساعت:  ١٤٫٠٠  تا  16 : 00   زمان   برگزاري&#x200E;"
            .replace("&#x200F;", "\u200F")
            .replace("&#x200E;", "\u200E")

        val parsed = parser.parseSessionText(messy)
        assertNotNull("Failed to parse normalized noderooms text", parsed)
        assertEquals("آزمایشگاه برق", parsed!!.courseName)
        assertEquals("02", parsed.groupCode)
        assertEquals(12, parsed.sessionNumber)
        assertEquals(1405, parsed.jalaliDate.year)
        assertEquals(10, parsed.jalaliDate.month)
        assertEquals(6, parsed.jalaliDate.day)
        assertEquals("14:00", parsed.startTimeText)
        assertEquals("16:00", parsed.endTimeText)
        assertEquals(NodeRoomSessionState.LIVE_NOW, parsed.state)
        assertTrue(parsed.state.isLive)

        // End time earlier than start time must NOT fabricate a wrong end time
        val reversed = parser.parseSessionText("نام درس گروه-جلسه ۳ 06 دی 05 ساعت 16:00 - 14:00 فرانرسیده")
        assertNotNull(reversed)
        assertEquals(0L, reversed!!.endTimeMillis)
        assertEquals("", reversed.endTimeText)

        // Missing end time remains unknown (0L)
        val noEnd = parser.parseSessionText("نام درس گروه-جلسه ۴ 06 دی 05 ساعت 14:00 فرانرسیده")
        assertNotNull(noEnd)
        assertEquals(0L, noEnd!!.endTimeMillis)
        assertEquals("14:00", noEnd.startTimeText)
    }

    @Test
    fun `preserves Stage 1 joinfuture and joinfast verbatim href stable hex ID and rejects testroom and menus`() {
        val hexUpper = "ABCDEF0123456789ABCDEF0123456789"
        val hexLower = hexUpper.lowercase()
        val expectedStableId = LmsCalendarParser.stableSessionIdFromHex(hexLower)

        val html = """
            <!DOCTYPE html>
            <html lang="fa" dir="rtl">
              <body>
                <header>
                  <nav>
                    <a href="/logout">خروج</a>
                    <a href="/jaam/joinfast/$hexLower/1">نام درس گروه-جلسه ۱ ۰۶ دی ۰۵ ساعت ۰۸:۰۰ - ۱۰:۰۰ زمان برگزاری</a>
                  </nav>
                </header>
                <main>
                  <div class="room">
                    <a href="/jaam/testroom">جلسه تست گروه-جلسه ۱ ۰۶ دی ۰۵ ساعت ۰۸:۰۰ - ۰۹:۰۰ زمان برگزاری</a>
                  </div>
                  <div class="room">
                    <a href="/jaam/joinfuture/$hexUpper">
                      ورزش ۱ برادران ۱۱-جلسه ۱۵ ۰۶ دی ۰۵ ساعت ۱۰:۰۰ - ۱۲:۰۰ زمان برگزاری
                    </a>
                  </div>
                  <div class="room">
                    <a href="jaam/joinfast/$hexLower/555">
                      ورزش ۱ برادران ۱۱-جلسه ۱۵ ۰۶ دی ۰۵ ساعت ۱۰:۰۰ - ۱۲:۰۰ زمان برگزاری
                    </a>
                  </div>
                  <div class="room">
                    <a href="/jaam/joinfuture/$hexLower">
                      ورزش ۱ برادران ۱۱-جلسه ۱۵ ۰۶ دی ۰۵ ساعت ۱۰:۰۰ - ۱۲:۰۰ زمان برگزاری
                    </a>
                  </div>
                  <div class="room">
                    <a href="/jaam/joinfast/shorthex/12">
                      درس نامعتبر ۰۱-جلسه ۳ ۰۶ دی ۰۵ ساعت ۱۲:۰۰ - ۱۴:۰۰ فرانرسیده
                    </a>
                  </div>
                  <table>
                    <tr>
                      <td>آمار زیستی ۰۱-جلسه ۵</td>
                      <td>۰۶ دی ۰۵</td>
                      <td>ساعت ۱۴:۰۰ - ۱۶:۰۰</td>
                      <td>فرانرسیده</td>
                      <td><a href="/jaam/joinfast/DEAD0000111122223333444455556666/77">ورود به جلسه</a></td>
                    </tr>
                  </table>
                  <a href="../jaam/testroom">جلسه تست برگزاری</a>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsNodeRoomsParser().parse(html) as NodeRoomsParseResult.Success
        assertEquals(2, result.regularSessions.size)
        assertTrue(result.diagnostics.rejectedTestRoomCount >= 2)
        assertEquals(1, result.diagnostics.rejectedInvalidHrefCount)
        assertEquals(2, result.diagnostics.duplicateMergedCount)

        val sport = result.regularSessions.first { it.normalizedHex == hexLower }
        assertEquals(expectedStableId, sport.id)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/555", sport.joinUrl)
        assertEquals(expectedStableId, sport.toClassSession()!!.id)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/555", sport.toClassSession()!!.joinUrl)

        val stats = result.regularSessions.first { it.sessionNumber == 5 }
        assertEquals("آمار زیستی", stats.courseName)
        assertEquals("01", stats.groupCode)
        assertEquals(NodeRoomSessionState.UPCOMING, stats.state)
        assertEquals(
            "https://lms3.ui.ac.ir/jaam/joinfast/DEAD0000111122223333444455556666/77",
            stats.joinUrl
        )
        assertEquals(
            LmsCalendarParser.stableSessionIdFromHex("dead0000111122223333444455556666"),
            stats.id
        )

        assertTrue(result.allSessions.none { it.title.contains("جلسه تست") || it.title.contains("خروج") })
    }

    @Test
    fun `handles empty html login page and exposes official noderooms url`() {
        assertEquals("https://lms3.ui.ac.ir/pages/noderooms", LmsUrlPolicy.OFFICIAL_NODEROOMS_URL)
        assertTrue(LmsNodeRoomsParser().parse("") is NodeRoomsParseResult.ParseError)
        assertTrue(LmsNodeRoomsParser().parse("   ") is NodeRoomsParseResult.ParseError)

        val loginHtml = """
            <html><body>
              <form action="/login"><input type="text" name="u"/><input type="password" name="p"/></form>
            </body></html>
        """.trimIndent()
        assertTrue(LmsNodeRoomsParser().parse(loginHtml) is NodeRoomsParseResult.SessionExpired)

        assertEquals(1405, JalaliDateConverter.normalizeJalaliYear(5))
        assertEquals(1399, JalaliDateConverter.normalizeJalaliYear(99))
        assertEquals(1405, JalaliDateConverter.normalizeJalaliYear(1405))
        assertTrue(JalaliDateConverter.isValidJalaliDate(1405, 10, 6))
        assertFalse(JalaliDateConverter.isValidJalaliDate(1405, 10, 31))
    }
}
