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

@Database(entities = [SubjectEntity::class, SubpromptEntity::class], version = 2, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun contextDao(): ContextDao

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

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "voice_ai_cheat.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build().also { INSTANCE = it }
            }
        }
    }
}
