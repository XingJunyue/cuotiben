package app.cuotiben.data

import androidx.room.*
import app.cuotiben.fsrs.Card
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "questions", indices = [Index("due"), Index("subject")])
data class Question(
    @PrimaryKey val id: String,
    /** 0.5.3 起是科目内序号（每科各自从 1 编号，显示成「No. N」）；0 = 还没编号（启动/同步后补上）。 */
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
    // —— 0.2.0 ——
    /** 错因（逗号分隔，取自 [ErrorCause.all]）。 */
    @ColumnInfo(defaultValue = "''") val errorCause: String = "",
    /** 已掌握/归档：默认不出现在列表和复习里。 */
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false,
    /** 连续答对（良好/简单）次数，达到阈值自动归档。 */
    @ColumnInfo(defaultValue = "0") val correctStreak: Int = 0,
    /** 一题多图（JSON，见 [QImage]）；为空串时按旧版单图字段（hasImage/imageDriveId）理解。 */
    @ColumnInfo(defaultValue = "''") val images: String = "",
    // —— 0.5.3 ——
    /** 0.5.3 之前的全局编号（早先传进笔记本的 PDF 抬头印的是它）；0 = 没有。 */
    @ColumnInfo(defaultValue = "0") val legacySerial: Int = 0,
    /** 正确答案栏是 AI 给的参考答案（用户改过答案就清掉）。 */
    @ColumnInfo(defaultValue = "0") val aiAnswer: Boolean = false,
) {
    val card get() = Card(state, stability, difficulty, due, lastReview, reps, lapses)
    val tagList get() = splitList(tags)
    val knowledgeList get() = splitList(knowledge)
    val causeList get() = splitList(errorCause)
    /** 全部图片：新版读 [images]；旧版单图 = 一张「题干」图，文件名用题目 id。 */
    val imageList: List<QImage> get() = if (images.isNotEmpty()) QImage.decode(images)
        else if (hasImage) listOf(QImage(id, QImage.Q, imageDriveId, imageUploaded)) else emptyList()
    /** 封面图：优先题干图。 */
    val coverImage: QImage? get() = imageList.let { l -> l.firstOrNull { it.group == QImage.Q } ?: l.firstOrNull() }
    val title: String get() = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.let { LatexPlain.toPlain(it) } ?: if (hasImage) "拍照题 No. $serial" else "No. $serial"
    /** 带科目的题号（每科各自编号，跨科提到时用）：「高等数学 No. 3」。 */
    val ref: String get() = "$subject No. $serial".trim()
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

/** 助手对话里的一条消息（按题目存，随题目同步）。role = user / assistant。 */
@Entity(tableName = "chat", indices = [Index("questionId")])
data class ChatMsg(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val questionId: String,
    val role: String,
    val content: String,
    val at: Long,
    /** 快捷芯片的种类（explain / similar / rephrase / gotit），自由输入为空。 */
    val kind: String = "",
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

    @Query("SELECT COUNT(*) FROM questions WHERE deleted = 0 AND archived = 0 AND due <= :t")
    suspend fun dueCount(t: Long): Int

    @Query("SELECT COALESCE(MAX(serial), 0) FROM questions")
    suspend fun maxSerial(): Int

    /** 这一科用过的最大号（含已删的，删除不回收号）；不算 [exceptId] 自己。 */
    @Query("SELECT COALESCE(MAX(serial), 0) FROM questions WHERE subjectId = :sid AND id != :exceptId")
    suspend fun maxNoIn(sid: String, exceptId: String): Int

    @Query("SELECT COUNT(*) FROM questions WHERE subjectId = :sid AND id != :exceptId AND deleted = 0 AND serial = :no")
    suspend fun noTaken(sid: String, no: Int, exceptId: String): Int

    /** 只改编号（重排用；不动 updatedAt）。 */
    @Query("UPDATE questions SET serial = :no, dirty = 1 WHERE id = :id")
    suspend fun setNo(id: String, no: Int)

    @Query("SELECT * FROM questions WHERE deleted = 0 AND subjectId = :sid")
    suspend fun bySubject(sid: String): List<Question>

    /** 只改笔记本两个字段（不碰别的列，免得盖掉同时进行的同步写入）。 */
    @Query("UPDATE questions SET notebookPending = :pending, notebookSource = :source WHERE id = :id")
    suspend fun setNotebookState(id: String, pending: Boolean, source: String?)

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

    /** 撤销一次复习评分（助手记的）。 */
    @Query("DELETE FROM reviews WHERE id = :id")
    suspend fun deleteLog(id: Long)
    @Insert suspend fun insertLogs(l: List<ReviewLog>)

    @Transaction
    suspend fun replaceWithLogs(q: Question, logs: List<ReviewLog>) {
        upsert(q); deleteLogsFor(q.id); insertLogs(logs)
    }

    // —— 助手对话 ——
    @Query("SELECT * FROM chat WHERE questionId = :id ORDER BY at, id")
    fun observeChat(id: String): Flow<List<ChatMsg>>

    @Query("SELECT * FROM chat WHERE questionId = :id ORDER BY at, id")
    suspend fun chatFor(id: String): List<ChatMsg>

    @Insert suspend fun insertChat(m: ChatMsg): Long

    @Query("SELECT * FROM chat WHERE id = :id")
    suspend fun chatMsg(id: Long): ChatMsg?

    /** 改一条消息的文字（助手操作记录撤销后标「已撤销」）。 */
    @Query("UPDATE chat SET content = :content WHERE id = :id")
    suspend fun setChatContent(id: Long, content: String)
    @Insert suspend fun insertChats(m: List<ChatMsg>)

    @Query("DELETE FROM chat WHERE questionId = :id")
    suspend fun deleteChatFor(id: String)

    @Transaction
    suspend fun replaceChat(id: String, msgs: List<ChatMsg>) { deleteChatFor(id); insertChats(msgs) }

    /** 每串对话的最后一条（题目对话和「助手」栏的随手问都在里面），最近的在前。 */
    @Query("SELECT * FROM chat WHERE id IN (SELECT MAX(id) FROM chat GROUP BY questionId) ORDER BY at DESC, id DESC LIMIT :limit")
    fun observeThreads(limit: Int): Flow<List<ChatMsg>>

    /** 随手问存成错题：整串消息挪到新题目名下。 */
    @Query("UPDATE chat SET questionId = :to WHERE questionId = :from")
    suspend fun moveChat(from: String, to: String)
}

@Database(entities = [Question::class, ReviewLog::class, ChatMsg::class], version = 4, exportSchema = false)
abstract class Db : RoomDatabase() {
    abstract fun dao(): QDao

    companion object {
        /** 0.1.4：题目按科目 id 归属（改名不丢笔记本）。 */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE questions ADD COLUMN subjectId TEXT NOT NULL DEFAULT ''")
            }
        }

        /** 0.2.0：错因、归档、连续答对、一题多图（旧单图字段保留，读时兼容）；助手对话表。 */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE questions ADD COLUMN errorCause TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE questions ADD COLUMN archived INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE questions ADD COLUMN correctStreak INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE questions ADD COLUMN images TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `questionId` TEXT NOT NULL, `role` TEXT NOT NULL, `content` TEXT NOT NULL, `at` INTEGER NOT NULL, `kind` TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_questionId` ON `chat` (`questionId`)")
            }
        }

        /**
         * 0.5.3：每科独立题号。旧的全局编号存进 legacySerial（笔记本里早先的 PDF 用它对应），
         * serial 清零，启动时按科目、记录时间重排成 1、2、3…（[Repo.renumber]）。另加「AI 参考答案」标记。
         */
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE questions ADD COLUMN legacySerial INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE questions ADD COLUMN aiAnswer INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE questions SET legacySerial = serial, serial = 0")
            }
        }
        val ALL_MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
    }
}
