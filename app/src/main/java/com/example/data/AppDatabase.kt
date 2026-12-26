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
import com.example.domain.LogCategory
import com.example.domain.SessionStatus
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
    val autoJoinEnabled: Boolean = true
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
        autoJoinEnabled = autoJoinEnabled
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
            autoJoinEnabled = s.autoJoinEnabled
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
    version = 2,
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

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "lms_assistant.db"
                ).addMigrations(MIGRATION_1_2).build().also { INSTANCE = it }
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
     * Merges freshly parsed sessions while preserving already-sent greeting/closing flags
     * so re-syncing the calendar can never cause duplicate messages.
     */
    suspend fun saveSyncedSessions(fresh: List<ClassSession>) {
        val existingMap = db.classSessionDao().getLiveSessions().associateBy { it.id }
        val merged = fresh.map { session ->
            val existing = existingMap[session.id]
            val kept = if (existing != null) {
                session.copy(
                    greetingSent = existing.greetingSent,
                    closingSent = existing.closingSent,
                    autoJoinEnabled = existing.autoJoinEnabled,
                    status = if (existing.status == SessionStatus.ACTIVE_LISTENING.name ||
                        existing.status == SessionStatus.COMPLETED.name
                    ) {
                        runCatching { SessionStatus.valueOf(existing.status) }
                            .getOrDefault(session.status)
                    } else {
                        session.status
                    }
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

    suspend fun purgeInvalidLiveSessions() {
        val strictJoinFuture = Regex(
            "^https://lms3\\.ui\\.ac\\.ir/jaam/joinfuture/[0-9a-fA-F]{32}(?:$|[/?#])",
            RegexOption.IGNORE_CASE
        )
        val existing = db.classSessionDao().getLiveSessions()
        val invalid = existing.filter { entity ->
            !strictJoinFuture.containsMatchIn(entity.joinUrl) ||
                entity.joinUrl.contains("testroom", ignoreCase = true)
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
