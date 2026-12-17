package app.cuotiben.data

import androidx.room.*
import app.cuotiben.fsrs.Card
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "questions", indices = [Index("due"), Index("subject")])
data class Question(
    @PrimaryKey val id: String,
    val serial: Int,
    /** 显示用的科目名（冗余存一份，改名时批量更新）；归属以 [subjectId] 为准。 */
    val subject: String,
    @ColumnInfo(defaultValue = "''") val subjectId: String = "",
    val text: String = "",
    val hasImage: Boolean = false,
    val imageDriveId: String? = null,
    val imageUploaded: Boolean = false,
    val wrongAnswer: String = "",
    val correctAnswer: String = "",
    val note: String = "",
    val tags: String = "",
    val knowledge: String = "",
    val assistant: String = "",
    val similar: String = "",
    val createdAt: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
    // —— 本地同步状态（不参与 LWW 比较）——
    val dirty: Boolean = true,
    val driveFileId: String? = null,
    val notebookPending: Boolean = false,
    val notebookSource: String? = null,
    // —— FSRS ——
    val state: Int = 0,
    val stability: Double = 0.0,
    val difficulty: Double = 0.0,
    val due: Long = 0L,
    val lastReview: Long = 0L,
    val reps: Int = 0,
    val lapses: Int = 0,
) {
    val card get() = Card(state, stability, difficulty, due, lastReview, reps, lapses)
    val tagList get() = splitList(tags)
    val knowledgeList get() = splitList(knowledge)
    val title: String get() = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: if (hasImage) "拍照题 No. $serial" else "No. $serial"
    fun withCard(c: Card) = copy(state = c.state, stability = c.stability, difficulty = c.difficulty, due = c.due, lastReview = c.lastReview, reps = c.reps, lapses = c.lapses)
}

@Entity(tableName = "reviews", indices = [Index("questionId"), Index("at")])
data class ReviewLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val questionId: String,
    val rating: Int,
    val at: Long,
    val elapsedDays: Double,
    val intervalMs: Long,
)

@Dao
interface QDao {
    @Query("SELECT * FROM questions WHERE deleted = 0 ORDER BY createdAt DESC")
    fun observe(): Flow<List<Question>>

    @Query("SELECT * FROM questions WHERE deleted = 0 ORDER BY createdAt DESC")
    suspend fun all(): List<Question>

    @Query("SELECT * FROM questions")
    suspend fun allIncludingDeleted(): List<Question>

    @Query("SELECT * FROM questions WHERE id = :id")
    suspend fun get(id: String): Question?

    @Query("SELECT * FROM questions WHERE id = :id")
    fun observeOne(id: String): Flow<Question?>

    @Query("SELECT * FROM questions WHERE dirty = 1")
    suspend fun dirty(): List<Question>

    @Query("SELECT * FROM questions WHERE notebookPending = 1 AND deleted = 0")
    suspend fun notebookPending(): List<Question>

    @Query("SELECT COUNT(*) FROM questions WHERE notebookPending = 1 AND deleted = 0")
    fun observeNotebookPending(): Flow<Int>

    @Query("SELECT COUNT(*) FROM questions WHERE dirty = 1")
    fun observeDirty(): Flow<Int>

    @Query("SELECT COUNT(*) FROM questions WHERE deleted = 0 AND due <= :t")
    suspend fun dueCount(t: Long): Int

    @Query("SELECT COALESCE(MAX(serial), 0) FROM questions")
    suspend fun maxSerial(): Int

    @Query("SELECT * FROM questions WHERE deleted = 0 AND subjectId = :sid")
    suspend fun bySubject(sid: String): List<Question>

    @Upsert suspend fun upsert(q: Question)
    @Upsert suspend fun upsertAll(q: List<Question>)

    @Query("SELECT * FROM reviews ORDER BY at")
    fun observeLogs(): Flow<List<ReviewLog>>

    @Query("SELECT * FROM reviews WHERE questionId = :id ORDER BY at")
    suspend fun logsFor(id: String): List<ReviewLog>

    @Query("SELECT * FROM reviews ORDER BY at")
    suspend fun allLogs(): List<ReviewLog>

    @Query("DELETE FROM reviews WHERE questionId = :id")
    suspend fun deleteLogsFor(id: String)

    @Insert suspend fun insertLog(l: ReviewLog)
    @Insert suspend fun insertLogs(l: List<ReviewLog>)

    @Transaction
    suspend fun replaceWithLogs(q: Question, logs: List<ReviewLog>) {
        upsert(q); deleteLogsFor(q.id); insertLogs(logs)
    }
}

@Database(entities = [Question::class, ReviewLog::class], version = 2, exportSchema = false)
abstract class Db : RoomDatabase() {
    abstract fun dao(): QDao

    companion object {
        /** 0.1.4：题目按科目 id 归属（改名不丢笔记本）。 */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE questions ADD COLUMN subjectId TEXT NOT NULL DEFAULT ''")
            }
        }
    }
}
