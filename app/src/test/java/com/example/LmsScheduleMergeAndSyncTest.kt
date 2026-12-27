package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.LocalRepository
import com.example.domain.CalendarParseResult
import com.example.domain.ClassSession
import com.example.domain.JalaliDateConverter
import com.example.domain.LmsCalendarParser
import com.example.domain.LmsScheduleMerger
import com.example.domain.NodeRoomSession
import com.example.domain.NodeRoomSessionState
import com.example.domain.NodeRoomsParseResult
import com.example.domain.SessionStatus
import com.example.domain.SimpleDateYmd
import com.example.domain.TwoSourceMergeResult
import com.example.network.LmsSessionClient
import com.example.network.WebViewSessionPrepResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class LmsScheduleMergeAndSyncTest {

    private val start14 = JalaliDateConverter.toTehranEpochMillis(1405, 10, 6, 14, 0)
    private val end1530 = JalaliDateConverter.toTehranEpochMillis(1405, 10, 6, 15, 30)
    private val end1600 = JalaliDateConverter.toTehranEpochMillis(1405, 10, 6, 16, 0)

    private fun makeNodeRoom(
        hexUrl: String?,
        state: NodeRoomSessionState = NodeRoomSessionState.LIVE_NOW,
        title: String = "الگوریتم 01-جلسه 12",
        start: Long = start14,
        end: Long = end1600,
        isSupplementary: Boolean = false
    ): NodeRoomSession {
        val normHex = hexUrl?.let { LmsCalendarParser.extractNormalizedSessionHex(it) }
        val id = normHex?.let { LmsCalendarParser.stableSessionIdFromHex(it) } ?: "nr_linkless_1"
        return NodeRoomSession(
            id = id,
            courseName = "الگوریتم",
            groupCode = "01",
            sessionNumber = 12,
            title = title,
            jalaliDate = SimpleDateYmd(1405, 10, 6),
            sourceDateLabel = "06 دی 05",
            startTimeMillis = start,
            endTimeMillis = end,
            startTimeText = "14:00",
            endTimeText = if (end > 0L) "16:00" else "",
            state = state,
            rawStateText = state.labelFa,
            isSupplementary = isSupplementary,
            joinUrl = hexUrl,
            normalizedHex = normHex
        )
    }

    @Test
    fun `Today calendar wins on serverStatus and endTime conflict while filling missing fields from noderooms`() {
        val hexUpper = "112233445566778899AABBCCDDEEFF00"
        val hexLower = hexUpper.lowercase()

        // Conflict case: Today says NOT_HELD + 15:30 end, noderooms says LIVE_NOW + 16:00 end
        val todayConflict = ClassSession(
            id = "legacy_today_id",
            title = "",
            startTimeMillis = 0L,
            endTimeMillis = end1530,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hexLower",
            sourceDateLabel = "",
            status = SessionStatus.SCHEDULED,
            serverStatus = NodeRoomSessionState.NOT_HELD
        )
        val nrConflict = makeNodeRoom(
            hexUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexUpper/42",
            state = NodeRoomSessionState.LIVE_NOW,
            title = "اندیشه اسلامی 2 06-جلسه 15",
            start = start14,
            end = end1600
        )

        // Missing-in-Today case: Today has UNKNOWN status and 0L end -> preserve noderooms valid status & end
        val hex2 = "AABBCCDDEEFF00112233445566778899"
        val todayNoEndNoStatus = ClassSession(
            id = "today_2",
            title = "ریاضی عمومی 01-جلسه 8",
            startTimeMillis = start14,
            endTimeMillis = 0L,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hex2/7",
            sourceDateLabel = "یک‌شنبه - 6 دی ماه 1405",
            status = SessionStatus.SCHEDULED,
            serverStatus = NodeRoomSessionState.UNKNOWN
        )
        val nrFallback = makeNodeRoom(
            hexUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/${hex2.lowercase()}",
            state = NodeRoomSessionState.UPCOMING,
            title = "ریاضی عمومی",
            start = start14,
            end = end1600
        )

        val merged = LmsScheduleMerger.mergeSessions(
            todaySessions = listOf(todayConflict, todayNoEndNoStatus),
            nodeRoomSessions = listOf(nrConflict, nrFallback)
        )

        assertEquals(2, merged.sessions.size)
        assertEquals(1, merged.diagnostics.conflictsResolvedFromToday)
        assertEquals(2, merged.diagnostics.duplicatesMerged)

        val resolvedConflict = merged.sessions.first { it.id == LmsCalendarParser.stableSessionIdFromHex(hexLower) }
        // Today wins on serverStatus and endTimeMillis
        assertEquals(NodeRoomSessionState.NOT_HELD, resolvedConflict.serverStatus)
        assertEquals(end1530, resolvedConflict.endTimeMillis)
        // Valid metadata preserved from noderooms
        assertEquals("اندیشه اسلامی 2 06-جلسه 15", resolvedConflict.title)
        assertEquals(start14, resolvedConflict.startTimeMillis)
        assertEquals("06 دی 05", resolvedConflict.sourceDateLabel)
        // joinfast kept verbatim instead of downgrading to joinfuture
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$hexUpper/42", resolvedConflict.joinUrl)
        // Local status stays neutral SCHEDULED in merger output
        assertEquals(SessionStatus.SCHEDULED, resolvedConflict.status)

        val resolvedFallback = merged.sessions.first { it.id == LmsCalendarParser.stableSessionIdFromHex(hex2.lowercase()) }
        assertEquals(NodeRoomSessionState.UPCOMING, resolvedFallback.serverStatus)
        assertEquals(end1600, resolvedFallback.endTimeMillis)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$hex2/7", resolvedFallback.joinUrl)
    }

    @Test
    fun `deduplicates by lowercased hex keeps latest joinfast verbatim drops testroom and separates linkless noderooms`() {
        val hexLower = "deadbeef01234567deadbeef01234567"
        val hexUpper = hexLower.uppercase()
        val stableId = LmsCalendarParser.stableSessionIdFromHex(hexLower)

        val nrFuture = makeNodeRoom("https://lms3.ui.ac.ir/jaam/joinfuture/$hexLower", state = NodeRoomSessionState.UPCOMING)
        val nrFastOld = makeNodeRoom("https://lms3.ui.ac.ir/jaam/joinfast/$hexUpper/10", state = NodeRoomSessionState.LIVE_NOW, isSupplementary = true)
        val nrTestRoom = makeNodeRoom("https://lms3.ui.ac.ir/jaam/testroom", title = "جلسه تست")
        val nrLinkless = makeNodeRoom(null, title = "کلاس بدون لینک")

        val todayFastNew = ClassSession(
            id = "other_id",
            title = "مدارهای منطقی 02-جلسه 9",
            startTimeMillis = start14,
            endTimeMillis = end1530,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/999",
            sourceDateLabel = "یک‌شنبه - 6 دی ماه 1405"
        )
        val todayFutureLate = ClassSession(
            id = "late_id",
            title = "مدارهای منطقی 02-جلسه 9",
            startTimeMillis = start14,
            endTimeMillis = 0L,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hexUpper",
            sourceDateLabel = "یک‌شنبه - 6 دی ماه 1405"
        )

        val merged = LmsScheduleMerger.mergeSessions(
            todaySessions = listOf(todayFastNew, todayFutureLate),
            nodeRoomSessions = listOf(nrFuture, nrFastOld, nrTestRoom, nrLinkless)
        )

        assertEquals(1, merged.sessions.size)
        assertEquals(stableId, merged.sessions[0].id)
        assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/999", merged.sessions[0].joinUrl)
        assertEquals(1, merged.diagnostics.droppedInvalidOrTestRoom)
        assertEquals(1, merged.linklessNodeRoomSessions.size)
        assertEquals(1, merged.diagnostics.linklessNodeRoomsCount)
    }

    @Test
    fun `shared Mutex serializes sync session entry and cookie clear so they never overlap`() = runTest {
        val client = LmsSessionClient()
        val activeCount = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val events = mutableListOf<String>()

        fun enter(name: String) {
            val now = activeCount.incrementAndGet()
            maxConcurrent.updateAndGet { prev -> maxOf(prev, now) }
            synchronized(events) { events.add("start:$name") }
        }

        fun exit(name: String) {
            synchronized(events) { events.add("end:$name") }
            activeCount.decrementAndGet()
        }

        val calHtml = """
            <html dir="rtl"><body>
              <header><a href="/logout">خروج</a></header>
              <main>
                <h4>یک‌شنبه - 6 دی ماه 1405</h4>
                <div class="dattime">
                  <a href="/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa">اندیشه اسلامی 2 06-جلسه 15 » شروع از ساعت 14:00 در کلاس اندیشه اسلامی 2 06</a>
                </div>
              </main>
            </body></html>
        """.trimIndent()
        val nrHtml = """
            <html dir="rtl"><body>
              <header><a href="/logout">خروج</a></header>
              <main>
                <div class="room">
                  <a href="/jaam/joinfast/1111111111111111AAAAAAAAAAAAAAAA/55">اندیشه اسلامی 2 06-جلسه 15 ۰۶ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ زمان برگزاری</a>
                </div>
              </main>
            </body></html>
        """.trimIndent()

        val jobSync = async {
            client.fetchAndParseMergedScheduleWith {
                enter("sync")
                delay(120)
                exit("sync")
                Result.success(calHtml) to Result.success(nrHtml)
            }
        }
        val jobEntry = async {
            client.ensureSessionForWebViewWith {
                enter("entry")
                delay(120)
                exit("entry")
                WebViewSessionPrepResult.Ready("باقی - علی")
            }
        }
        val jobClear = async {
            client.withSessionLock {
                enter("clear")
                delay(60)
                exit("clear")
            }
        }

        awaitAll(jobSync, jobEntry, jobClear)
        assertEquals("Operations MUST NEVER run concurrently under shared Mutex!", 1, maxConcurrent.get())
        assertEquals(6, events.size)
        assertFalse(client.sessionMutex.isLocked)
    }

    @Test
    fun `partial failure in either source leaves existing healthy cache completely untouched`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(db)
            val hex = "1111111111111111aaaaaaaaaaaaaaaa"
            val healthy = ClassSession(
                id = LmsCalendarParser.stableSessionIdFromHex(hex),
                title = "درس سالم قبلی",
                startTimeMillis = start14,
                endTimeMillis = end1600,
                joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hex/12",
                sourceDateLabel = "06 دی 05",
                status = SessionStatus.ACTIVE_LISTENING,
                greetingSent = true,
                closingSent = false,
                autoJoinEnabled = false,
                serverStatus = NodeRoomSessionState.LIVE_NOW
            )
            repo.saveSyncedSessions(listOf(healthy))

            val validCalendar = CalendarParseResult.Success(listOf(healthy), "ui-lms-jaam-strict")
            val validNodeRooms = NodeRoomsParseResult.Success(
                regularSessions = listOf(makeNodeRoom("https://lms3.ui.ac.ir/jaam/joinfast/$hex/12")),
                supplementarySessions = emptyList()
            )

            // 1) Calendar fails
            val fail1 = LmsScheduleMerger.mergeResults(
                CalendarParseResult.ParseError("خطا", "diag"),
                validNodeRooms
            )
            assertTrue(fail1 is TwoSourceMergeResult.PartialFailure)
            assertFalse(repo.saveMergedResultSafely(fail1))

            // 2) Calendar empty
            val fail2 = LmsScheduleMerger.mergeResults(
                CalendarParseResult.Success(emptyList(), "ui-lms-empty-calendar"),
                validNodeRooms
            )
            assertTrue(fail2 is TwoSourceMergeResult.PartialFailure)
            assertFalse(repo.saveMergedResultSafely(fail2))

            // 3) noderooms expired
            val fail3 = LmsScheduleMerger.mergeResults(
                validCalendar,
                NodeRoomsParseResult.SessionExpired("منقضی")
            )
            assertTrue(fail3 is TwoSourceMergeResult.PartialFailure)
            assertFalse(repo.saveMergedResultSafely(fail3))

            // 4) noderooms empty
            val fail4 = LmsScheduleMerger.mergeResults(
                validCalendar,
                NodeRoomsParseResult.Success(emptyList(), emptyList())
            )
            assertTrue(fail4 is TwoSourceMergeResult.PartialFailure)
            assertFalse(repo.saveMergedResultSafely(fail4))

            // 5) HTTP failure via client
            val client = LmsSessionClient()
            val fail5 = client.fetchAndParseMergedScheduleWith {
                Result.success("<html dir='rtl'><body></body></html>") to Result.failure(IOException("timeout"))
            }
            assertTrue(fail5 is TwoSourceMergeResult.PartialFailure)
            assertFalse(repo.saveMergedResultSafely(fail5))

            // Cache must be 100% intact!
            val stillCached = repo.getLiveSessions()
            assertEquals(1, stillCached.size)
            assertEquals("درس سالم قبلی", stillCached[0].title)
            assertEquals(SessionStatus.ACTIVE_LISTENING, stillCached[0].status)
            assertTrue(stillCached[0].greetingSent)
            assertFalse(stillCached[0].autoJoinEnabled)
            assertEquals(NodeRoomSessionState.LIVE_NOW, stillCached[0].serverStatus)
        } finally {
            db.close()
        }
    }

    @Test
    fun `preserves greeting closing autoJoin flags and ALL local statuses separately from serverStatus`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(db)
            val hex = "2222222222222222bbbbbbbbbbbbbbbb"
            val id = LmsCalendarParser.stableSessionIdFromHex(hex)

            // Test every local status stays intact across server resync & serverStatus changes
            for (localStatus in SessionStatus.values()) {
                repo.clearAllSessions()
                val seeded = ClassSession(
                    id = id,
                    title = "فیزیک 01-جلسه 3",
                    startTimeMillis = start14,
                    endTimeMillis = end1600,
                    joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hex",
                    sourceDateLabel = "06 دی 05",
                    status = localStatus,
                    greetingSent = true,
                    closingSent = true,
                    autoJoinEnabled = false,
                    serverStatus = NodeRoomSessionState.UPCOMING
                )
                repo.saveSyncedSessions(listOf(seeded))

                // Incoming server sync brings new serverStatus=LIVE_NOW and default local status=SCHEDULED, false flags
                val serverUpdate = seeded.copy(
                    joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/${hex.uppercase()}/777",
                    status = SessionStatus.SCHEDULED,
                    greetingSent = false,
                    closingSent = false,
                    autoJoinEnabled = true,
                    serverStatus = NodeRoomSessionState.LIVE_NOW
                )
                repo.saveSyncedSessions(listOf(serverUpdate))

                val after = repo.getSessionById(id)
                assertNotNull(after)
                val expectedStatus = if (localStatus == SessionStatus.COMPLETED || localStatus == SessionStatus.CANCELLED) {
                    SessionStatus.SCHEDULED
                } else {
                    localStatus
                }
                assertEquals("Local status $localStatus sync rule mismatch", expectedStatus, after!!.status)
                assertEquals("Server status MUST update independently", NodeRoomSessionState.LIVE_NOW, after.serverStatus)
                assertTrue(after.greetingSent)
                assertTrue(after.closingSent)
                assertFalse(after.autoJoinEnabled)
                assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/${hex.uppercase()}/777", after.joinUrl)

                // Direct serverStatus update must NOT change local status
                repo.updateServerStatus(id, NodeRoomSessionState.NOT_HELD)
                assertEquals(expectedStatus, repo.getSessionById(id)!!.status)
                assertEquals(NodeRoomSessionState.NOT_HELD, repo.getSessionById(id)!!.serverStatus)

                // Direct local status update must NOT change serverStatus
                repo.updateSessionStatus(id, SessionStatus.CANCELLED)
                assertEquals(SessionStatus.CANCELLED, repo.getSessionById(id)!!.status)
                assertEquals(NodeRoomSessionState.NOT_HELD, repo.getSessionById(id)!!.serverStatus)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `MIGRATION_2_3 adds serverStatus defaulting to UNKNOWN without losing existing data`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_v2_v3.db"
        context.deleteDatabase(dbName)
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE class_sessions (
                            id TEXT NOT NULL PRIMARY KEY,
                            title TEXT NOT NULL,
                            startTimeMillis INTEGER NOT NULL,
                            endTimeMillis INTEGER NOT NULL,
                            joinUrl TEXT NOT NULL,
                            sourceDateLabel TEXT NOT NULL,
                            status TEXT NOT NULL,
                            greetingSent INTEGER NOT NULL,
                            closingSent INTEGER NOT NULL,
                            isDryRun INTEGER NOT NULL,
                            autoJoinEnabled INTEGER NOT NULL DEFAULT 1
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        "INSERT INTO class_sessions VALUES ('s1', 'درس', 1000, 2000, 'https://lms3.ui.ac.ir/jaam/joinfuture/0123456789ABCDEF0123456789ABCDEF', '', 'CANCELLED', 1, 1, 0, 0)"
                    )
                }

                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        try {
            AppDatabase.MIGRATION_2_3.migrate(db)
            db.query("SELECT status, serverStatus, greetingSent, closingSent, autoJoinEnabled FROM class_sessions WHERE id = 's1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("CANCELLED", cursor.getString(0))
                assertEquals("UNKNOWN", cursor.getString(1))
                assertEquals(1, cursor.getInt(2))
                assertEquals(1, cursor.getInt(3))
                assertEquals(0, cursor.getInt(4))
            }
        } finally {
            db.close()
            helper.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `CancellationException is always rethrown and never swallowed as sync or entry error`() = runTest {
        val client = LmsSessionClient()

        var syncCancelled = false
        try {
            client.fetchAndParseMergedScheduleWith {
                throw CancellationException("user cancelled sync")
            }
        } catch (_: CancellationException) {
            syncCancelled = true
        }
        assertTrue("CancellationException from fetchPages must be rethrown!", syncCancelled)
        assertFalse(client.sessionMutex.isLocked)

        var wrappedCancelled = false
        try {
            client.fetchAndParseMergedScheduleWith {
                Result.failure<String>(CancellationException("wrapped cancel")) to Result.success("<html/>")
            }
        } catch (_: CancellationException) {
            wrappedCancelled = true
        }
        assertTrue("CancellationException inside Result.failure must be rethrown!", wrappedCancelled)
        assertFalse(client.sessionMutex.isLocked)

        var entryCancelled = false
        try {
            client.ensureSessionForWebViewWith {
                throw CancellationException("user cancelled entry")
            }
        } catch (_: CancellationException) {
            entryCancelled = true
        }
        assertTrue("CancellationException from session entry must be rethrown!", entryCancelled)
        assertFalse(client.sessionMutex.isLocked)
    }
}
