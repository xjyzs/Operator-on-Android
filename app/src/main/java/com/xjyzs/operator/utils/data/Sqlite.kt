package com.xjyzs.operator.utils.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.xjyzs.operator.utils.sharedGson

enum class Role { USER, ASSISTANT, TOOL }
enum class Status { STREAMING, DONE, ERROR, CANCELLED }

@Immutable
sealed interface ImageMarker {
    @Immutable
    data class Tap(val x: Float, val y: Float) : ImageMarker

    @Immutable
    data class Swipe(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : ImageMarker
}

@Immutable
data class ChatMessage(
    val id: Long = 0,
    val parentId: Long = 0,
    val role: Role,
    val text: String = "",
    val reasoningContent: String? = null,
    val accessibilityReadable: Boolean? = null,
    val inlineImage: String? = null,
    val imageMarker: ImageMarker? = null,
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val status: Status = Status.DONE,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "messages", indices = [Index(value = ["sessionId", "parentId"])])
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val parentId: Long,
    val role: String,
    val text: String,
    val reasoningContent: String?,
    val accessibilityReadable: Boolean?,
    val toolCallsJson: String?,
    val toolCallId: String?,
    val status: String,
    val createdAt: Long
)

fun ChatMessage.toEntity(sid: Long) = MessageEntity(
    id,
    sid,
    parentId,
    role.name,
    text,
    reasoningContent,
    accessibilityReadable,
    toolCalls.takeIf { it.isNotEmpty() }?.let { sharedGson.toJson(it) },
    toolCallId,
    status.name,
    createdAt
)

fun MessageEntity.toModel() = ChatMessage(
    id = id,
    parentId = parentId,
    role = Role.valueOf(role),
    text = text,
    reasoningContent = reasoningContent,
    accessibilityReadable = accessibilityReadable,
    inlineImage = null,
    imageMarker = null,
    toolCalls = toolCallsJson?.let { sharedGson.fromJson(it, Array<ToolCall>::class.java).toList() }
        ?: emptyList(),
    toolCallId = toolCallId,
    status = Status.valueOf(status),
    createdAt = createdAt)

data class SessionFirstMessage(
    val sessionId: Long, val text: String
)

@Dao
interface MessageDao {
    @Insert
    suspend fun insert(e: MessageEntity): Long

    @Update
    suspend fun update(e: MessageEntity)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM messages WHERE sessionId = :sid ORDER BY id DESC")
    suspend fun latest(sid: Long): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE sessionId = :sid ORDER BY id ASC")
    suspend fun allInSession(sid: Long): List<MessageEntity>

    @Query("SELECT MAX(sessionId) FROM messages")
    suspend fun maxSessionId(): Long?

    /**
     * 将上次进程被杀时遗留的流式消息设为 CANCELLED，并清除未执行完的工具调用
     */
    @Query("UPDATE messages SET status = 'CANCELLED', toolCallsJson = NULL WHERE status = 'STREAMING'")
    suspend fun fixStreaming()

    @Query("SELECT DISTINCT sessionId FROM messages ORDER BY sessionId DESC")
    suspend fun allSessionIds(): List<Long>

    @Query("SELECT * FROM messages WHERE sessionId = :sid AND role = 'USER' ORDER BY id ASC LIMIT 1")
    suspend fun firstUserMessage(sid: Long): MessageEntity?

    @Query(
        "SELECT m.sessionId, m.text FROM messages m " + "INNER JOIN (SELECT sessionId, MIN(id) AS minId FROM messages WHERE role = 'USER' GROUP BY sessionId) f " + "ON m.sessionId = f.sessionId AND m.id = f.minId"
    )
    suspend fun allSessionFirstUserMessages(): List<SessionFirstMessage>

    @Query("DELETE FROM messages WHERE sessionId = :sid")
    suspend fun deleteSession(sid: Long)
}

@Immutable
data class SessionTokens(
    val completionTokens: Long = 0L,
    val promptTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val generationDurationNs: Long = 0L,
    val ttftTotalNs: Long = 0L,
    val ttftCount: Long = 0L
) {
    val cacheHitPercent: Double
        get() = if (promptTokens > 0L) (cachedTokens.toDouble() / promptTokens.toDouble()) * 100.0 else 0.0

    val outputSpeedTokPerSec: Double
        get() = if (generationDurationNs > 0L && completionTokens > 0L) {
            completionTokens.toDouble() / (generationDurationNs.toDouble() / 1_000_000_000.0)
        } else 0.0

    val avgTtftMs: Double
        get() = if (ttftCount > 0L) {
            (ttftTotalNs.toDouble() / ttftCount.toDouble()) / 1_000_000.0
        } else 0.0
}

@Entity(tableName = "session_tokens")
data class SessionTokensEntity(
    @PrimaryKey val sessionId: Long,
    val completionTokens: Long,
    val promptTokens: Long,
    val cachedTokens: Long,
    val generationDurationNs: Long,
    val ttftTotalNs: Long,
    val ttftCount: Long
)

fun SessionTokens.toEntity(sid: Long) = SessionTokensEntity(
    sessionId = sid,
    completionTokens = completionTokens,
    promptTokens = promptTokens,
    cachedTokens = cachedTokens,
    generationDurationNs = generationDurationNs,
    ttftTotalNs = ttftTotalNs,
    ttftCount = ttftCount
)

fun SessionTokensEntity.toModel() = SessionTokens(
    completionTokens = completionTokens,
    promptTokens = promptTokens,
    cachedTokens = cachedTokens,
    generationDurationNs = generationDurationNs,
    ttftTotalNs = ttftTotalNs,
    ttftCount = ttftCount
)

@Dao
interface SessionTokensDao {
    @Query("SELECT * FROM session_tokens WHERE sessionId = :sid")
    suspend fun get(sid: Long): SessionTokensEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(e: SessionTokensEntity)

    @Query("DELETE FROM session_tokens WHERE sessionId = :sid")
    suspend fun delete(sid: Long)

    @Query("SELECT MAX(sessionId) FROM session_tokens")
    suspend fun maxSessionId(): Long?
}

@Database(
    entities = [MessageEntity::class, SessionTokensEntity::class],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun sessionTokensDao(): SessionTokensDao

    companion object {
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `session_tokens` (
                        `sessionId` INTEGER NOT NULL,
                        `completionTokens` INTEGER NOT NULL,
                        `promptTokens` INTEGER NOT NULL,
                        `cachedTokens` INTEGER NOT NULL,
                        `generationDurationNs` INTEGER NOT NULL,
                        `ttftTotalNs` INTEGER NOT NULL,
                        `ttftCount` INTEGER NOT NULL,
                        PRIMARY KEY(`sessionId`)
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var inst: AppDatabase? = null
        fun get(ctx: Context): AppDatabase = inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(ctx.applicationContext, AppDatabase::class.java, "chat.db")
                .addMigrations(MIGRATION_2_3)
                .fallbackToDestructiveMigration(true).build().also { inst = it }
        }
    }
}