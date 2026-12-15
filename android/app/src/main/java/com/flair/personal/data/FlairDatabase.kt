package com.flair.personal.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "tasks", indices = [Index("conversationId")])
data class TaskRow(
    @PrimaryKey val id: String,
    val conversationId: String,
    val prompt: String,
    val providerId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val status: String = "running",
    val detail: String = "",
    val checkpoint: String? = null,
    val deviceCheck: String? = null,
    val attachmentIds: String = "",
    val awaitingInput: Boolean = false,
    val modelId: String? = null,
    val reasoning: String? = null,
    val workspaceUri: String? = null
)

@Entity(tableName = "messages", indices = [Index("conversationId")])
data class MessageRow(
    @PrimaryKey val id: String,
    val conversationId: String,
    val taskId: String,
    val isUser: Boolean,
    val text: String,
    val createdAt: Long
)

@Entity(tableName = "steps", indices = [Index("taskId")])
data class StepRow(
    @PrimaryKey val id: String,
    val taskId: String,
    val tool: String,
    val status: String,
    val detail: String,
    val createdAt: Long
)

@Entity(tableName = "artifacts")
data class ArtifactRow(
    @PrimaryKey val id: String,
    val taskId: String,
    val name: String,
    val mimeType: String,
    val bytes: Long,
    val createdAt: Long
)

@Entity(tableName = "notes")
data class NoteRow(
    @PrimaryKey val id: String,
    val title: String,
    val body: String,
    val status: String,
    val createdAt: Long
)

@Entity(tableName = "calendar_entries")
data class CalendarRow(
    @PrimaryKey val operationId: String,
    val calendarId: Long,
    val eventId: Long,
    val reminderId: Long,
    val title: String,
    val description: String,
    val startMillis: Long,
    val endMillis: Long,
    val zoneId: String,
    val minutesBefore: Int,
    val cancelled: Boolean = false
)

@Entity(tableName = "action_results")
data class ActionResultRow(@PrimaryKey val id: String, val result: String)

@Entity(tableName = "token_usage", indices = [Index("day")])
data class TokenUsageRow(
    @PrimaryKey val id: String,
    val day: String,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val totalTokens: Long
)

data class TokenUsageDay(val day: String, val inputTokens: Long?, val outputTokens: Long?, val totalTokens: Long, val requests: Int)

@Dao
interface FlairDao {
    @Query("SELECT * FROM tasks ORDER BY createdAt DESC")
    fun observeTasks(): Flow<List<TaskRow>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt, isUser DESC, id")
    fun observeMessages(conversationId: String): Flow<List<MessageRow>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND taskId != :taskId ORDER BY createdAt DESC, isUser LIMIT 30")
    suspend fun priorMessages(conversationId: String, taskId: String): List<MessageRow>

    @Query("SELECT * FROM steps ORDER BY createdAt, id")
    fun observeSteps(): Flow<List<StepRow>>

    @Query("SELECT * FROM artifacts ORDER BY createdAt DESC")
    fun observeArtifacts(): Flow<List<ArtifactRow>>

    @Query("SELECT * FROM notes ORDER BY createdAt DESC")
    fun observeNotes(): Flow<List<NoteRow>>

    @Query("""SELECT day, CASE WHEN COUNT(inputTokens) = COUNT(*) THEN SUM(inputTokens) END AS inputTokens,
        CASE WHEN COUNT(outputTokens) = COUNT(*) THEN SUM(outputTokens) END AS outputTokens, SUM(totalTokens) AS totalTokens,
        COUNT(*) AS requests FROM token_usage GROUP BY day ORDER BY day DESC LIMIT 400""")
    fun observeTokenDays(): Flow<List<TokenUsageDay>>

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun task(id: String): TaskRow?

    @Query("SELECT * FROM steps WHERE id = :id")
    suspend fun step(id: String): StepRow?

    @Query("SELECT * FROM artifacts WHERE id = :id")
    suspend fun artifact(id: String): ArtifactRow?

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun note(id: String): NoteRow?

    @Query("SELECT * FROM calendar_entries WHERE operationId = :id")
    suspend fun calendarEntry(id: String): CalendarRow?

    @Query("SELECT * FROM calendar_entries WHERE cancelled = 0 ORDER BY startMillis DESC LIMIT 40")
    suspend fun activeCalendarEntries(): List<CalendarRow>

    @Query("SELECT result FROM action_results WHERE id = :id")
    suspend fun actionResult(id: String): String?

    @Query("UPDATE tasks SET status = 'interrupted', detail = '上次运行已中断，可以继续。', updatedAt = :now WHERE status = 'running'")
    suspend fun markInterrupted(now: Long)

    @Query("UPDATE steps SET status = 'interrupted', detail = '执行结果待核对' WHERE status = 'running'")
    suspend fun markStepsInterrupted()

    @Upsert suspend fun saveTask(row: TaskRow)
    @Upsert suspend fun saveMessage(row: MessageRow)
    @Upsert suspend fun saveStep(row: StepRow)
    @Upsert suspend fun saveArtifact(row: ArtifactRow)
    @Upsert suspend fun saveNote(row: NoteRow)
    @Upsert suspend fun saveCalendarEntry(row: CalendarRow)
    @Upsert suspend fun saveActionResult(row: ActionResultRow)
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    suspend fun recordUsage(row: TokenUsageRow)
}

@Database(
    entities = [TaskRow::class, MessageRow::class, StepRow::class, ArtifactRow::class, NoteRow::class,
        CalendarRow::class, ActionResultRow::class, TokenUsageRow::class],
    version = 2
)
abstract class FlairDatabase : RoomDatabase() {
    abstract fun dao(): FlairDao

    companion object {
        private val migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN modelId TEXT")
                db.execSQL("ALTER TABLE tasks ADD COLUMN reasoning TEXT")
                db.execSQL("ALTER TABLE tasks ADD COLUMN workspaceUri TEXT")
                db.execSQL("""CREATE TABLE token_usage (
                    id TEXT NOT NULL PRIMARY KEY, day TEXT NOT NULL, inputTokens INTEGER, outputTokens INTEGER,
                    totalTokens INTEGER NOT NULL)""")
                db.execSQL("CREATE INDEX index_token_usage_day ON token_usage(day)")
            }
        }

        fun open(context: Context): FlairDatabase =
            Room.databaseBuilder(context.applicationContext, FlairDatabase::class.java, "flair.db")
                .addMigrations(migration).build()
    }
}
