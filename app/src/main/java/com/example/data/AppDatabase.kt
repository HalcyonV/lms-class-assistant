package com.example.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.domain.ActivityLogEntry
import com.example.domain.ClassSession
import com.example.domain.LmsCalendarParser
import com.example.domain.LogCategory
import com.example.domain.NodeRoomSessionState
import com.example.domain.OngoingSessionPolicy
import com.example.domain.SessionStatus
import com.example.domain.TwoSourceMergeResult
import com.example.domain.UserAttendanceStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "class_sessions")
data class ClassSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val startTimeMillis: Long,
    val endTimeMillis: Long,
    val joinUrl: String,
    val sourceDateLabel: String,
    val status: String,
    val greetingSent: Boolean,
    val closingSent: Boolean,
    val isDryRun: Boolean,
    val autoJoinEnabled: Boolean = true,
    val serverStatus: String = NodeRoomSessionState.UNKNOWN.name,
    val userStatus: String = UserAttendanceStatus.IDLE.name,
    val endedByInstructor: Boolean = false,
    val isSupplementary: Boolean = false
) {
    fun toDomain() = ClassSession(
        id = id,
        title = title,
        startTimeMillis = startTimeMillis,
        endTimeMillis = endTimeMillis,
        joinUrl = joinUrl,
        sourceDateLabel = sourceDateLabel,
        status = runCatching { SessionStatus.valueOf(status) }.getOrDefault(SessionStatus.SCHEDULED),
        greetingSent = greetingSent,
        closingSent = closingSent,
        isDryRun = isDryRun,
        autoJoinEnabled = autoJoinEnabled,
        serverStatus = runCatching { NodeRoomSessionState.valueOf(serverStatus) }
            .getOrDefault(NodeRoomSessionState.UNKNOWN),
        userStatus = runCatching { UserAttendanceStatus.valueOf(userStatus) }
            .getOrDefault(UserAttendanceStatus.IDLE),
        endedByInstructor = endedByInstructor,
        isSupplementary = isSupplementary
    )

    companion object {
        fun fromDomain(s: ClassSession) = ClassSessionEntity(
            id = s.id,
            title = s.title,
            startTimeMillis = s.startTimeMillis,
            endTimeMillis = s.endTimeMillis,
            joinUrl = s.joinUrl,
            sourceDateLabel = s.sourceDateLabel,
            status = s.status.name,
            greetingSent = s.greetingSent,
            closingSent = s.closingSent,
            isDryRun = s.isDryRun,
            autoJoinEnabled = s.autoJoinEnabled,
            serverStatus = s.serverStatus.name,
            userStatus = s.userStatus.name,
            endedByInstructor = s.endedByInstructor,
            isSupplementary = s.isSupplementary
        )
    }
}

@Entity(tableName = "activity_logs")
data class ActivityLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampMillis: Long,
    val category: String,
    val message: String,
    val classTitle: String?,
    val isDryRun: Boolean
) {
    fun toDomain() = ActivityLogEntry(
        id = id,
        timestampMillis = timestampMillis,
        category = runCatching { LogCategory.valueOf(category) }.getOrDefault(LogCategory.SYSTEM),
        message = message,
        classTitle = classTitle,
        isDryRun = isDryRun
    )
}

@Dao
interface ClassSessionDao {
    @Query("SELECT * FROM class_sessions WHERE isDryRun = 0 ORDER BY startTimeMillis ASC")
    fun observeLiveSessions(): Flow<List<ClassSessionEntity>>

    @Query("SELECT * FROM class_sessions WHERE isDryRun = 0 ORDER BY startTimeMillis ASC")
    suspend fun getLiveSessions(): List<ClassSessionEntity>

    @Query("SELECT * FROM class_sessions WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ClassSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ClassSessionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: ClassSessionEntity)

    @Query("UPDATE class_sessions SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)

    @Query("UPDATE class_sessions SET userStatus = :userStatus, status = :status WHERE id = :id")
    suspend fun updateUserAttendance(id: String, userStatus: String, status: String)

    @Query("UPDATE class_sessions SET userStatus = 'LEFT_BY_USER', status = CASE WHEN endedByInstructor = 1 THEN status ELSE 'SCHEDULED' END WHERE id = :id")
    suspend fun markUserLeftSession(id: String)

    @Query("UPDATE class_sessions SET endedByInstructor = 1, status = 'COMPLETED' WHERE id = :id")
    suspend fun markEndedByInstructor(id: String)

    @Query("UPDATE class_sessions SET serverStatus = :serverStatus WHERE id = :id")
    suspend fun updateServerStatus(id: String, serverStatus: String)

    @Query("UPDATE class_sessions SET greetingSent = 1 WHERE id = :id")
    suspend fun markGreetingSent(id: String)

    @Query("UPDATE class_sessions SET closingSent = 1 WHERE id = :id")
    suspend fun markClosingSent(id: String)

    @Query("UPDATE class_sessions SET autoJoinEnabled = :enabled WHERE id = :id")
    suspend fun updateAutoJoinEnabled(id: String, enabled: Boolean)

    @Query("DELETE FROM class_sessions WHERE isDryRun = 0")
    suspend fun clearLiveSessions()

    @Query("DELETE FROM class_sessions")
    suspend fun clearAll()
}

@Dao
interface ActivityLogDao {
    @Query("SELECT * FROM activity_logs ORDER BY timestampMillis DESC, id DESC LIMIT 300")
    fun observeLogs(): Flow<List<ActivityLogEntity>>

    @Insert
    suspend fun insert(entry: ActivityLogEntity)

    @Query("DELETE FROM activity_logs")
    suspend fun clearAll()
}

@Database(
    entities = [ClassSessionEntity::class, ActivityLogEntity::class],
    version = 5,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun classSessionDao(): ClassSessionDao
    abstract fun activityLogDao(): ActivityLogDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE class_sessions ADD COLUMN autoJoinEnabled INTEGER NOT NULL DEFAULT 1")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE class_sessions ADD COLUMN serverStatus TEXT NOT NULL DEFAULT 'UNKNOWN'")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE class_sessions ADD COLUMN userStatus TEXT NOT NULL DEFAULT 'IDLE'")
                db.execSQL("ALTER TABLE class_sessions ADD COLUMN endedByInstructor INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE class_sessions ADD COLUMN isSupplementary INTEGER NOT NULL DEFAULT 0")
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "lms_assistant.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build().also { INSTANCE = it }
            }
        }
    }
}

class LocalRepository(private val db: AppDatabase) {
    fun observeLiveSessions(): Flow<List<ClassSession>> =
        db.classSessionDao().observeLiveSessions().map { list -> list.map { it.toDomain() } }

    fun observeLogs(): Flow<List<ActivityLogEntry>> =
        db.activityLogDao().observeLogs().map { list -> list.map { it.toDomain() } }

    suspend fun getLiveSessions(): List<ClassSession> =
        db.classSessionDao().getLiveSessions().map { it.toDomain() }

    suspend fun getSessionById(id: String): ClassSession? =
        db.classSessionDao().getById(id)?.toDomain()

    /**
     * Commits a two-source merge ONLY when [mergeResult] is [TwoSourceMergeResult.CompleteSuccess].
     * Partial failures (error, empty, invalid in either source) leave the existing healthy cache untouched.
     */
    suspend fun saveMergedResultSafely(mergeResult: TwoSourceMergeResult): Boolean {
        if (mergeResult !is TwoSourceMergeResult.CompleteSuccess) {
            return false
        }
        if (mergeResult.sessions.isEmpty()) {
            return false
        }
        saveSyncedSessions(mergeResult.sessions)
        return true
    }

    /**
     * Merges freshly parsed sessions while preserving already-sent greeting/closing flags,
     * auto-join preference, and the user's local lifecycle [SessionStatus].
     * Server status ([ClassSession.serverStatus]) is stored separately and never overwrites local status.
     */
    suspend fun saveSyncedSessions(fresh: List<ClassSession>) {
        val existingList = db.classSessionDao().getLiveSessions()
        val existingMap = existingList.associateBy { it.id }
        val existingByHex = LinkedHashMap<String, ClassSessionEntity>()
        for (item in existingList) {
            val hex = LmsCalendarParser.extractNormalizedSessionHex(item.joinUrl) ?: continue
            val prev = existingByHex[hex]
            if (prev == null || (LmsCalendarParser.isJoinFastUrl(item.joinUrl) && !LmsCalendarParser.isJoinFastUrl(prev.joinUrl))) {
                existingByHex[hex] = item
            }
        }

        // Deduplicate incoming sessions by normalized hex (preferring latest joinfast verbatim href)
        val normalizedFresh = LinkedHashMap<String, ClassSession>()
        for (session in fresh) {
            val hex = LmsCalendarParser.extractNormalizedSessionHex(session.joinUrl)
            val key = hex ?: session.id
            val prev = normalizedFresh[key]
            if (prev == null || LmsCalendarParser.isJoinFastUrl(session.joinUrl)) {
                normalizedFresh[key] = session
            }
        }

        val merged = normalizedFresh.values.map { session ->
            val hex = LmsCalendarParser.extractNormalizedSessionHex(session.joinUrl)
            val existing = existingMap[session.id] ?: hex?.let { existingByHex[it] }
            val kept = if (existing != null) {
                val existingLocalStatus = runCatching { SessionStatus.valueOf(existing.status) }
                    .getOrDefault(session.status)
                val existingUserStatus = runCatching { UserAttendanceStatus.valueOf(existing.userStatus) }
                    .getOrDefault(session.userStatus)
                // Sticky non-instructor COMPLETED/CANCELLED MUST NOT block a fresh LIVE_NOW sync
                val resolvedLocalStatus = if (
                    session.serverStatus == NodeRoomSessionState.LIVE_NOW &&
                    !existing.endedByInstructor &&
                    (existingLocalStatus == SessionStatus.COMPLETED || existingLocalStatus == SessionStatus.CANCELLED)
                ) {
                    SessionStatus.SCHEDULED
                } else {
                    existingLocalStatus
                }
                val stableIdFromHex = hex?.let { LmsCalendarParser.stableSessionIdFromHex(it) }
                val resolvedId = if (stableIdFromHex != null && existing.id == stableIdFromHex) {
                    existing.id
                } else {
                    session.id
                }
                session.copy(
                    id = resolvedId,
                    greetingSent = existing.greetingSent,
                    closingSent = existing.closingSent,
                    autoJoinEnabled = existing.autoJoinEnabled,
                    status = resolvedLocalStatus,
                    serverStatus = session.serverStatus,
                    userStatus = existingUserStatus,
                    endedByInstructor = existing.endedByInstructor,
                    isSupplementary = session.isSupplementary || existing.isSupplementary
                )
            } else {
                session
            }
            ClassSessionEntity.fromDomain(kept)
        }
        db.withTransaction {
            db.classSessionDao().clearLiveSessions()
            if (merged.isNotEmpty()) {
                db.classSessionDao().upsertAll(merged)
            }
        }
    }

    suspend fun updateSessionStatus(id: String, status: SessionStatus) {
        db.classSessionDao().updateStatus(id, status.name)
    }

    suspend fun updateUserAttendance(id: String, userStatus: UserAttendanceStatus, status: SessionStatus) {
        db.classSessionDao().updateUserAttendance(id, userStatus.name, status.name)
    }

    suspend fun markUserLeftSession(id: String) {
        db.classSessionDao().markUserLeftSession(id)
    }

    suspend fun markEndedByInstructor(id: String) {
        db.classSessionDao().markEndedByInstructor(id)
    }

    suspend fun updateServerStatus(id: String, serverStatus: NodeRoomSessionState) {
        db.classSessionDao().updateServerStatus(id, serverStatus.name)
    }

    suspend fun markGreetingSent(id: String) {
        db.classSessionDao().markGreetingSent(id)
    }

    suspend fun markClosingSent(id: String) {
        db.classSessionDao().markClosingSent(id)
    }

    suspend fun setSessionAutoJoin(id: String, enabled: Boolean) {
        db.classSessionDao().updateAutoJoinEnabled(id, enabled)
    }

    suspend fun log(
        category: LogCategory,
        message: String,
        classTitle: String? = null,
        isDryRun: Boolean = false
    ) {
        db.activityLogDao().insert(
            ActivityLogEntity(
                timestampMillis = System.currentTimeMillis(),
                category = category.name,
                message = message,
                classTitle = classTitle,
                isDryRun = isDryRun
            )
        )
    }

    suspend fun clearLogs() {
        db.activityLogDao().clearAll()
    }

    suspend fun purgeInvalidLiveSessions(serverNowMillis: Long = 0L) {
        val existing = db.classSessionDao().getLiveSessions()
        val invalid = existing.filter { entity ->
            val badUrl = LmsCalendarParser.extractNormalizedSessionHex(entity.joinUrl) == null ||
                entity.joinUrl.contains("testroom", ignoreCase = true)
            if (badUrl || entity.endedByInstructor) {
                true
            } else if (serverNowMillis > 0L) {
                val domain = entity.toDomain()
                val effectiveEnd = OngoingSessionPolicy.effectiveEndTimeMillis(domain)
                domain.startTimeMillis > 0L && effectiveEnd > 0L &&
                    serverNowMillis >= effectiveEnd + OngoingSessionPolicy.END_SAFETY_MARGIN_MILLIS
            } else {
                false
            }
        }
        if (invalid.isNotEmpty()) {
            val valid = existing.filterNot { it in invalid }
            db.withTransaction {
                db.classSessionDao().clearLiveSessions()
                if (valid.isNotEmpty()) {
                    db.classSessionDao().upsertAll(valid)
                }
            }
        }
    }

    suspend fun clearAllSessions() {
        db.classSessionDao().clearAll()
    }
}
