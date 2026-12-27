package com.voiceaicheat.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "subjects")
data class SubjectEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val systemPrompt: String,
    val sttGlossary: String = ""
)

@Entity(
    tableName = "subprompts",
    foreignKeys = [
        ForeignKey(
            entity = SubjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["subjectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("subjectId")]
)
data class SubpromptEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val subjectId: Int,
    val name: String,
    val instruction: String
)

data class SubjectWithSubprompts(
    @Embedded val subject: SubjectEntity,
    @Relation(parentColumn = "id", entityColumn = "subjectId")
    val subprompts: List<SubpromptEntity>
)

@Dao
interface ContextDao {
    @Transaction
    @Query("SELECT * FROM subjects ORDER BY id ASC")
    fun observeAll(): Flow<List<SubjectWithSubprompts>>

    @Transaction
    @Query("SELECT * FROM subjects ORDER BY id ASC")
    suspend fun getAll(): List<SubjectWithSubprompts>

    @Query("SELECT COUNT(*) FROM subjects")
    suspend fun subjectCount(): Int

    @Insert
    suspend fun insertSubject(subject: SubjectEntity): Long

    @Update
    suspend fun updateSubject(subject: SubjectEntity)

    @Delete
    suspend fun deleteSubject(subject: SubjectEntity)

    @Insert
    suspend fun insertSubprompt(subprompt: SubpromptEntity): Long

    @Update
    suspend fun updateSubprompt(subprompt: SubpromptEntity)

    @Delete
    suspend fun deleteSubprompt(subprompt: SubpromptEntity)
}

@Entity(tableName = "chat_sessions")
data class ChatSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val subjectId: Int,
    val subjectName: String,
    val pinned: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "chat_turns",
    foreignKeys = [
        ForeignKey(
            entity = ChatSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["chatId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("chatId")]
)
data class ChatTurnEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val chatId: Int,
    val role: String, // "user" | "model"
    val text: String,
    val createdAt: Long
)

@Entity(tableName = "offline_notes")
data class OfflineNoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val content: String,
    val updatedAt: Long
)

@Dao
interface MemoryDao {
    @Query("SELECT * FROM chat_sessions ORDER BY pinned DESC, updatedAt DESC")
    fun observeChats(): Flow<List<ChatSessionEntity>>

    @Query("SELECT * FROM chat_sessions ORDER BY pinned DESC, updatedAt DESC LIMIT :limit")
    suspend fun getRecentChats(limit: Int = 40): List<ChatSessionEntity>

    @Query("SELECT * FROM chat_sessions WHERE id = :id LIMIT 1")
    suspend fun getChatById(id: Int): ChatSessionEntity?

    @Insert
    suspend fun insertChat(chat: ChatSessionEntity): Long

    @Update
    suspend fun updateChat(chat: ChatSessionEntity)

    @Query("UPDATE chat_sessions SET pinned = :pinned WHERE id = :chatId")
    suspend fun setChatPinned(chatId: Int, pinned: Boolean)

    @Query("DELETE FROM chat_sessions WHERE id = :chatId")
    suspend fun deleteChat(chatId: Int)

    @Query("SELECT * FROM chat_turns WHERE chatId = :chatId ORDER BY id ASC")
    fun observeTurns(chatId: Int): Flow<List<ChatTurnEntity>>

    @Query("SELECT * FROM chat_turns WHERE chatId = :chatId ORDER BY id ASC")
    suspend fun getTurns(chatId: Int): List<ChatTurnEntity>

    @Insert
    suspend fun insertTurn(turn: ChatTurnEntity): Long

    @Query("SELECT * FROM offline_notes ORDER BY updatedAt DESC")
    fun observeNotes(): Flow<List<OfflineNoteEntity>>

    @Query("SELECT * FROM offline_notes ORDER BY updatedAt DESC")
    suspend fun getAllNotes(): List<OfflineNoteEntity>

    @Insert
    suspend fun insertNote(note: OfflineNoteEntity): Long

    @Update
    suspend fun updateNote(note: OfflineNoteEntity)

    @Delete
    suspend fun deleteNote(note: OfflineNoteEntity)
}

@Database(
    entities = [
        SubjectEntity::class,
        SubpromptEntity::class,
        ChatSessionEntity::class,
        ChatTurnEntity::class,
        OfflineNoteEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun contextDao(): ContextDao
    abstract fun memoryDao(): MemoryDao

    suspend fun seedDefaultsIfEmpty() {
        val dao = contextDao()
        if (dao.subjectCount() > 0) return

        val mathId = dao.insertSubject(
            SubjectEntity(
                name = "Математика",
                systemPrompt = "Отвечай как сильный преподаватель высшей математики. Пиши обычным текстом без Markdown (без **, __, #, *). Максимально компактно для экрана 128x64.",
                sttGlossary = DEFAULT_MATH_GLOSSARY
            )
        ).toInt()
        dao.insertSubprompt(
            SubpromptEntity(
                subjectId = mathId,
                name = "Шаги решения",
                instruction = "Дай только краткий пошаговый план решения и итоговый ответ."
            )
        )
        dao.insertSubprompt(
            SubpromptEntity(
                subjectId = mathId,
                name = "Производные",
                instruction = "Фокус на производных, интегралах и правилах дифференцирования."
            )
        )

        val physId = dao.insertSubject(
            SubjectEntity(
                name = "Физика",
                systemPrompt = "Отвечай как эксперт по общей физике. Указывай единицы СИ, без Markdown (без **, __, #, *) и без вводных фраз.",
                sttGlossary = DEFAULT_PHYS_GLOSSARY
            )
        ).toInt()
        dao.insertSubprompt(
            SubpromptEntity(
                subjectId = physId,
                name = "Кинематика",
                instruction = "Учитывай траекторию, скорость, ускорение и векторные проекции."
            )
        )
        dao.insertSubprompt(
            SubpromptEntity(
                subjectId = physId,
                name = "Электричество",
                instruction = "Закон Ома, правила Кирхгофа, цепи постоянного и переменного тока."
            )
        )

        val humId = dao.insertSubject(
            SubjectEntity(
                name = "Гуманитарные",
                systemPrompt = "История, литература, обществознание. Давай точные даты, имена и термины короткими пунктами без Markdown (без **, __, #, *).",
                sttGlossary = DEFAULT_HUM_GLOSSARY
            )
        ).toInt()
        dao.insertSubprompt(
            SubpromptEntity(
                subjectId = humId,
                name = "Даты и факты",
                instruction = "Только хронология, ключевые события и краткая суть."
            )
        )
    }

    companion object {
        const val DEFAULT_MATH_GLOSSARY =
            "Математика, формулы: y = x^2 - 2, f(x), дробь, корень, синус, косинус, логарифм, производная, интеграл, система уравнений, график."
        const val DEFAULT_PHYS_GLOSSARY =
            "Физика: скорость, ускорение, сила, масса, энергия, импульс, закон Ома, напряжение, ток, сопротивление, мощность, частота, формула, СИ."
        const val DEFAULT_HUM_GLOSSARY =
            "История, литература, обществознание: дата, год, век, реформа, война, договор, автор, роман, термин, понятие, причина, итог."

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE subjects ADD COLUMN sttGlossary TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    "UPDATE subjects SET sttGlossary = ? WHERE name LIKE 'Матем%' AND sttGlossary = ''",
                    arrayOf(DEFAULT_MATH_GLOSSARY)
                )
                db.execSQL(
                    "UPDATE subjects SET sttGlossary = ? WHERE name LIKE 'Физик%' AND sttGlossary = ''",
                    arrayOf(DEFAULT_PHYS_GLOSSARY)
                )
                db.execSQL(
                    "UPDATE subjects SET sttGlossary = ? WHERE name LIKE 'Гуман%' AND sttGlossary = ''",
                    arrayOf(DEFAULT_HUM_GLOSSARY)
                )
                // Clean old bold-Markdown instructions out of seeded subject prompts
                db.execSQL("UPDATE subjects SET systemPrompt = REPLACE(systemPrompt, '**', '')")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `chat_sessions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `subjectId` INTEGER NOT NULL,
                        `subjectName` TEXT NOT NULL,
                        `pinned` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `chat_turns` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `chatId` INTEGER NOT NULL,
                        `role` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        FOREIGN KEY(`chatId`) REFERENCES `chat_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_turns_chatId` ON `chat_turns` (`chatId`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `offline_notes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "voice_ai_cheat.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build().also { INSTANCE = it }
            }
        }
    }
}
