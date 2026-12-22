package app.cuotiben.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.room.Room
import androidx.room.withTransaction
import androidx.work.*
import app.cuotiben.fsrs.Fsrs
import app.cuotiben.fsrs.Rating
import app.cuotiben.sync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class NeedSignIn : Exception("需要登录 Google 账号")

data class Draft(
    val id: String? = null, val subject: String = "", val text: String = "",
    val wrongAnswer: String = "", val correctAnswer: String = "", val note: String = "",
    val tags: String = "", val knowledge: String = "",
    /** 科目 id；为空时按 [subject] 名字找，找不到就新建一门。 */
    val subjectId: String = "",
    /** 错因（逗号分隔）。 */
    val errorCause: String = "",
    /** 保留的已有图片；null = 全部保留。 */
    val keepImages: List<QImage>? = null,
    /** 新加的图片：(分组, 文件/内容 Uri)。 */
    val addImages: List<Pair<String, Uri>> = emptyList(),
)

/** AI 归类结果。[subject] 一定是用户已有科目之一（或 null）；[newSubject] 是列表里没有时建议新建的名字。 */
data class AiSuggestion(val subject: String?, val knowledge: List<String>, val newSubject: String?, val texts: AiTexts? = null,
    /** 0.5.3：题目没有标准答案时 AI 给的参考答案（含简要步骤，LaTeX）；没要或没给为 null。 */
    val answer: String? = null)

/** AI 读图转出的文字（按图片分组：题干 / 我的解法 / 标准解答；公式为 LaTeX）。没读出来的为 null。 */
data class AiTexts(val question: String?, val mine: String?, val answer: String?) {
    val isEmpty: Boolean get() = question == null && mine == null && answer == null
}

/** 保存后后台归类留下的提示（题目详情里显示成小签）。[fromId] = 被 AI 改动前的科目 id（没改动为 null）。 */
data class AiNote(val sug: AiSuggestion, val fromId: String?)

class Repo(private val ctx: Context) {
    val db = Room.databaseBuilder(ctx, Db::class.java, "cuotiben.db").addMigrations(*Db.ALL_MIGRATIONS).build()
    val dao = db.dao()
    val prefs = Prefs(ctx)
    val images = ImageStore(ctx)
    val fsrs = Fsrs()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncLock = Mutex()

    /** 刚点了删除、还在撤销窗口里的题：界面上先藏起来，窗口过了才真正删除（同步会删云端图片，删了就回不来）。 */
    private val hiddenIds = kotlinx.coroutines.flow.MutableStateFlow(emptySet<String>())
    private val pendingDeletes = java.util.concurrent.ConcurrentHashMap<String, Job>()

    val questions: Flow<List<Question>> = kotlinx.coroutines.flow.combine(dao.observe(), hiddenIds) { l, h -> if (h.isEmpty()) l else l.filter { it.id !in h } }
    /** 未归档的题（复习、统计、首页用）。 */
    val activeQuestions: Flow<List<Question>> = questions.map { l -> l.filter { !it.archived } }
    val logs: Flow<List<ReviewLog>> = dao.observeLogs()
    fun question(id: String) = dao.observeOne(id)
    val notebookPendingCount = dao.observeNotebookPending()
    val dirtyCount = dao.observeDirty()

    // ——————————————— 科目 ———————————————

    /** 科目列表（Compose 可观察）。 */
    val subjects: List<Subject> get() = prefs.subjects
    var subjectsInitDone by androidx.compose.runtime.mutableStateOf(false)
        private set
    /** 全新安装：初始化完、列表为空、还没勾过课程 → 显示一次性课程勾选。 */
    val subjectsNeedSetup: Boolean get() = subjectsInitDone && !prefs.subjectsSetupDone && prefs.subjects.isEmpty() && !waitingForCloudSubjects
    /** 0.5.4：已开同步、第一次同步还没结束（也没出错）：先等云端的科目，不急着弹课程勾选。 */
    private val waitingForCloudSubjects: Boolean get() = prefs.syncReady && prefs.lastSync == 0L && prefs.syncError.isEmpty()
    /** 保存后 AI 归类留下的提示，按题目 id。 */
    val aiNotes = androidx.compose.runtime.mutableStateMapOf<String, AiNote>()
    /** 给界面的一次性轻提示（MainActivity 收集后弹出）。 */
    val notices = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)

    // 必须放在上面这些字段之后：协程可能立刻在 IO 线程上跑
    init { scope.launch {
        runCatching { initSubjects() }.onFailure { android.util.Log.w("Repo", "initSubjects failed", it) }
        // 0.5.3：每科独立题号（升级后第一次启动把旧题按科目、记录时间排成 1、2、3…）
        runCatching { renumber() }.onFailure { android.util.Log.w("Repo", "renumber failed", it) }
        subjectsInitDone = true
        // 后台线程写的状态：立刻通知界面重组（否则偶尔要等下一次别的重组才弹出课程勾选）
        runCatching { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
    } }

    private fun <T> editSubjects(f: (List<Subject>) -> Pair<List<Subject>, T>): T = prefs.withMetaLock {
        val (n, r) = f(prefs.subjects)
        prefs.subjectsJson = Subjects.encode(n)
        r
    }

    fun subjectById(id: String): Subject? = prefs.subjects.firstOrNull { it.id == id }
    fun subjectByName(name: String): Subject? = Subjects.findByName(prefs.subjects, name)

    /** 按名字找科目，没有就加到末尾。 */
    fun ensureSubject(name: String): Subject = editSubjects { Subjects.add(it, name.ifBlank { "其他" }) }

    /** 按 id 登记（来自其他设备的题目）；同名已存在则返回那一门。 */
    private fun registerSubject(id: String, name: String): Subject = editSubjects { l ->
        val n = Subjects.norm(name).ifEmpty { "其他" }
        l.firstOrNull { it.id == id }?.let { return@editSubjects l to it }
        Subjects.findByName(l, n)?.let { return@editSubjects l to it }
        val s = Subject(id, n); (l + s) to s
    }

    /** 新加一门；空名或重名返回 null。 */
    fun addSubject(name: String): Subject? {
        val n = Subjects.norm(name)
        if (n.isEmpty()) return null
        return editSubjects<Subject?> { l -> if (Subjects.findByName(l, n) != null) Pair(l, null) else Subjects.add(l, n) }
            ?.also { prefs.subjectsSetupDone = true; requestSync() }
    }

    /** 全新安装的一次性勾选。 */
    fun completeSubjectSetup(names: List<String>) {
        val picked = names.map { Subjects.norm(it) }.filter { it.isNotEmpty() }.distinct().ifEmpty { listOf("其他") }
        editSubjects { l -> picked.fold(l) { acc, n -> Subjects.add(acc, n).first } to Unit }
        prefs.subjectsSetupDone = true
        if (prefs.lastSubjectId.isEmpty()) prefs.lastSubjectId = prefs.subjects.firstOrNull()?.id ?: ""
        requestSync()
    }

    fun moveSubject(id: String, delta: Int) { editSubjects { Subjects.move(it, id, delta) to Unit }; requestSync() }

    /** 改名：id 不变（笔记本映射跟着 id 走），题目上的显示名批量更新。重名/空名返回 false。 */
    suspend fun renameSubject(id: String, newName: String): Boolean = withContext(Dispatchers.IO) {
        val old = subjectById(id) ?: return@withContext false
        val ok = editSubjects { l -> val r = Subjects.rename(l, id, newName); (r ?: l) to (r != null) }
        if (!ok) return@withContext false
        val n = subjectById(id)!!.name
        if (n == old.name) return@withContext true
        val now = System.currentTimeMillis()
        for (q in dao.allIncludingDeleted()) {
            if (q.subjectId == id || (q.subjectId.isEmpty() && q.subject == old.name)) {
                dao.upsert(numbered(q, q.copy(subject = n, subjectId = id, updatedAt = now, dirty = true)))
            }
        }
        prefs.examSubjects = prefs.examSubjects.map { if (it == old.name) n else it }
        prefs.examsJson = Exam.encode(prefs.exams.map { e -> e.copy(subjects = e.subjects.map { if (it == old.name) n else it }) })
        requestSync()
        true
    }

    /** 该科目下（未删除的）题数。 */
    suspend fun subjectCount(id: String): Int = withContext(Dispatchers.IO) { dao.bySubject(id).size }

    /**
     * 删除科目：没有题时直接删；有题时必须给 [moveTo]（另一门科目的 id），先把题移过去再删。
     * 返回 false = 没删（有题却没给去处，或去处无效）。
     */
    suspend fun deleteSubject(id: String, moveTo: String? = null): Boolean = withContext(Dispatchers.IO) {
        val qs = dao.bySubject(id)
        if (qs.isNotEmpty()) {
            val target = moveTo?.takeIf { it != id }?.let { subjectById(it) } ?: return@withContext false
            val now = System.currentTimeMillis()
            for (q in qs.sortedWith(compareBy<Question>({ it.createdAt }, { it.id }))) {
                // 已在旧科目笔记本里的题，换科目后作为新题进新科目的笔记本
                val mirrored = q.notebookPending || q.notebookSource != null
                dao.upsert(numbered(q, q.copy(subjectId = target.id, subject = target.name, updatedAt = now, dirty = true)).copy(
                    notebookPending = prefs.notebookEnabled && mirrored, notebookSource = if (prefs.notebookEnabled && mirrored) null else q.notebookSource))
            }
            if (prefs.lastSubjectId == id) prefs.lastSubjectId = target.id
            requestSync()
        } else if (prefs.lastSubjectId == id) prefs.lastSubjectId = ""
        val name = subjectById(id)?.name
        editSubjects { Subjects.remove(it, id) to Unit }
        if (name != null) {
            prefs.examSubjects = prefs.examSubjects.filter { it != name }
            prefs.examsJson = Exam.encode(prefs.exams.map { e -> e.copy(subjects = e.subjects.filter { it != name }) })
        }
        prefs.notebookMap = JSONObject(prefs.notebookMap).apply { remove(id) }.toString()
        prefs.notebookMeta = JSONObject(prefs.notebookMeta).apply { remove(id) }.toString()
        requestSync()
        true
    }

    /** 新题默认科目：上次用过的；没有就第一门。 */
    fun defaultSubject(): Subject? = subjectById(prefs.lastSubjectId) ?: prefs.subjects.firstOrNull()

    /** 启动时：老用户从已有题目生成科目列表；补齐题目的 subjectId；笔记本映射从名字迁到 id。 */
    private suspend fun initSubjects() {
        val all = dao.allIncludingDeleted()
        if (prefs.subjectsJson.isEmpty()) {
            val used = all.filter { !it.deleted }.map { it.subject }
            if (used.isNotEmpty()) {
                editSubjects { l -> Subjects.legacySeed(used).fold(l) { acc, n -> Subjects.add(acc, n).first } to Unit }
                prefs.subjectsSetupDone = true
            }
        }
        for (q in all) {
            if (q.subjectId.isNotEmpty()) {
                if (subjectById(q.subjectId) == null && !q.deleted) registerSubject(q.subjectId, q.subject)
                continue
            }
            if (q.deleted) continue
            val s = ensureSubject(q.subject)
            // 本地补 id，不算一次修改（下次编辑时随题一起上传）
            dao.upsert(q.copy(subjectId = s.id, subject = s.name))
        }
        if (!prefs.notebookKeyedById) {
            val map = JSONObject(prefs.notebookMap); val meta = JSONObject(prefs.notebookMeta)
            val nMap = JSONObject(); val nMeta = JSONObject()
            for (k in map.keys()) {
                val sid = subjectById(k)?.id ?: subjectByName(k)?.id ?: ensureSubject(k).id
                nMap.put(sid, map.get(k)); meta.optJSONObject(k)?.let { nMeta.put(sid, it) }
            }
            prefs.notebookMap = nMap.toString(); prefs.notebookMeta = nMeta.toString()
            prefs.notebookKeyedById = true
        }
    }

    /** 收到一道题（同步/导入）后：保证它的科目在列表里；同名不同 id 时并到已有那门。 */
    private suspend fun adoptSubject(q: Question) {
        if (q.deleted) return
        val s = if (q.subjectId.isEmpty()) ensureSubject(q.subject) else {
            val known = subjectById(q.subjectId)
            if (known == null) registerSubject(q.subjectId, q.subject)
            else {
                // 另一台设备改了名：跟着改（不与别的科目重名时）
                if (known.name != Subjects.norm(q.subject) && q.subject.isNotBlank()) editSubjects { l -> (Subjects.rename(l, known.id, q.subject) ?: l) to Unit }
                subjectById(q.subjectId) ?: known
            }
        }
        if (s.id != q.subjectId || s.name != q.subject) {
            val cur = dao.get(q.id) ?: return
            if (s.id != cur.subjectId) {
                // 并到同名的另一门（0.5.4 同名科目合并）：取那一科的下一个号，改动传回云端
                dao.upsert(numbered(cur, cur.copy(subjectId = s.id, subject = s.name, updatedAt = maxOf(System.currentTimeMillis(), cur.updatedAt + 1), dirty = true)))
            } else dao.upsert(cur.copy(subject = s.name))
        }
    }

    // ——————————————— 题号（每科独立）———————————————

    /**
     * 新题、或换了科目的题：取新科目的下一个号（删掉的号不回收）。调用方显式改了号（撤销放回原科目）且那个号空着，就用它。
     * 同一科里改内容不动号。
     */
    private suspend fun numbered(old: Question?, n: Question): Question {
        if (n.deleted || n.subjectId.isEmpty()) return n
        if (old != null && old.subjectId == n.subjectId && n.serial > 0) return n
        val explicit = n.serial > 0 && (old == null || n.serial != old.serial)
        if (explicit && dao.noTaken(n.subjectId, n.serial, n.id) == 0) return n
        return n.copy(serial = dao.maxNoIn(n.subjectId, n.id) + 1)
    }

    /** 备份导入的题：号空着就沿用，撞号或没号就排到这科最后。 */
    private suspend fun numberOnArrival(q: Question): Question {
        if (q.deleted || q.subjectId.isEmpty()) return q
        if (q.serial > 0 && dao.noTaken(q.subjectId, q.serial, q.id) == 0) return q
        return q.copy(serial = dao.maxNoIn(q.subjectId, q.id) + 1)
    }

    /**
     * 检查每一科的题号：有没编号的（升级、旧同步文件）或重号的（两台手机离线各记了一道）就把这一科按记录时间
     * （同时刻按 id）重排成 1、2、3…——各台设备数据一样时算出的号也一样。号没问题的科目不动。返回改了几道。
     */
    internal suspend fun renumber(): Int = withContext(Dispatchers.IO) {
        db.withTransaction {
            var n = 0
            for ((_, list) in dao.allIncludingDeleted().filter { !it.deleted && it.subjectId.isNotEmpty() }.groupBy { it.subjectId }) {
                val nos = list.map { it.serial }
                if (nos.all { it > 0 } && nos.toSet().size == nos.size) continue
                list.sortedWith(compareBy<Question>({ it.createdAt }, { it.id })).forEachIndexed { i, q ->
                    if (q.serial != i + 1) { dao.setNo(q.id, i + 1); n++ }
                }
            }
            n
        }
    }

    // ——————————————— 编辑 ———————————————

    /** [autoClassify]：保存后在后台让 AI 归类（只用于用户没自己挑科目的新题）。保存从不等 AI。 */
    suspend fun save(d: Draft, autoClassify: Boolean = false): Question = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val old = d.id?.let { dao.get(it) }
        val id = old?.id ?: UUID.randomUUID().toString()
        val oldImgs = old?.imageList ?: emptyList()
        val kept = d.keepImages?.let { keep -> oldImgs.filter { o -> keep.any { it.key == o.key } } } ?: oldImgs
        val removed = oldImgs.filter { o -> kept.none { it.key == o.key } }
        removed.forEach { images.deleteAll(it.key) }
        val added = d.addImages.mapNotNull { (g, uri) -> val k = images.newKey(id); if (images.import(uri, k)) QImage(k, g) else null }
        val allImgs = kept + added
        val cover = allImgs.firstOrNull { it.group == QImage.Q } ?: allImgs.firstOrNull()
        val subj = d.subjectId.takeIf { it.isNotEmpty() }?.let { subjectById(it) } ?: ensureSubject(d.subject.ifBlank { "其他" })
        prefs.lastSubjectId = subj.id
        if (!prefs.subjectsSetupDone) prefs.subjectsSetupDone = true
        val base = old ?: Question(id = id, serial = 0, subject = subj.name, subjectId = subj.id, createdAt = now, updatedAt = now, due = now)
        val q = base.copy(
            subject = subj.name, subjectId = subj.id, text = d.text.trim(), wrongAnswer = d.wrongAnswer.trim(),
            correctAnswer = d.correctAnswer.trim(), note = d.note.trim(),
            tags = joinList(splitList(d.tags)), knowledge = joinList(splitList(d.knowledge)),
            errorCause = joinList(splitList(d.errorCause).filter { it in ErrorCause.all }),
            images = QImage.encode(allImgs), hasImage = allImgs.isNotEmpty(),
            imageDriveId = cover?.driveId, imageUploaded = allImgs.all { it.uploaded },
            updatedAt = now, dirty = true,
        ).let { n -> n.copy(aiAnswer = old != null && keepAiFlag(old, n)) }
        // 只有进笔记本 PDF 的内容变了才重新排队（没改内容的保存不算一次修订）；从没进过笔记本的题照旧排队
        val requeue = prefs.notebookEnabled && (old == null || old.notebookSource == null || notebookContentChanged(old, q))
        // 删掉的图片：Drive 上的旧图一并删掉（后台）
        val gone = removed.mapNotNull { it.driveId }
        if (gone.isNotEmpty()) scope.launch { runCatching { cloud()?.let { st -> gone.forEach { st.delete(it) } } } }
        writeKeepingNotebook(q, requeue)
        requestSync()
        // 保存后的 AI 只走一次请求：归科目 + 知识点 + 读图转文字（只补空栏）。失败/超时安静放弃，保存从不等它。
        val wantSubject = autoClassify && prefs.aiConfigured && prefs.aiAutoSubject
        val wantTexts = prefs.aiConfigured && prefs.aiVision && prefs.aiAutoRead && (old == null || added.isNotEmpty()) && needsTexts(q)
        // 没有标准答案：同一次请求顺便要一份参考答案（新题，或题目内容/图片变了才要，免得每次保存都问）
        val contentChanged = old == null || added.isNotEmpty() || old.text != q.text
        val wantAnswer = contentChanged && wantsAiAnswer(q)
        if (wantSubject || wantTexts || wantAnswer) scope.launch { runCatching { aiAfterSave(q.id, wantSubject, wantTexts, wantAnswer) } }
        else if (prefs.aiConfigured && prefs.aiAutoTag && q.knowledge.isBlank()) scope.launch { runCatching { autoTag(q.id) } }
        dao.get(q.id) ?: q
    }

    /**
     * 整行写回，但笔记本两个字段取库里最新的值（上传笔记本的协程可能刚改过它们）；[requeue] 时排队。
     * 读和写在同一个事务里，笔记本那边的定点更新插不进来。
     */
    private suspend fun writeKeepingNotebook(q: Question, requeue: Boolean = false) = db.withTransaction {
        val fresh = dao.get(q.id)
        dao.upsert(numbered(fresh, q).copy(
            notebookPending = requeue || (fresh?.notebookPending ?: q.notebookPending),
            notebookSource = if (fresh != null) fresh.notebookSource else q.notebookSource,
        ))
    }

    /** 删除，但先给 [delayMs] 的撤销时间；返回撤销函数。应用在窗口内被杀掉 = 没删（宁可不删）。 */
    fun deleteWithUndo(id: String, delayMs: Long): () -> Unit {
        hiddenIds.value = hiddenIds.value + id
        val job = scope.launch {
            delay(delayMs)
            runCatching { delete(id) }
            pendingDeletes.remove(id)
            hiddenIds.value = hiddenIds.value - id
        }
        pendingDeletes[id] = job
        return {
            if (pendingDeletes.remove(id)?.also { it.cancel() } != null) hiddenIds.value = hiddenIds.value - id
        }
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        val q = dao.get(id) ?: return@withContext
        dao.upsert(q.copy(deleted = true, updatedAt = System.currentTimeMillis(), dirty = true, notebookPending = false))
        requestSync()
    }

    private suspend fun touch(id: String, f: (Question) -> Question) {
        val q = db.withTransaction {
            val q = dao.get(id) ?: return@withTransaction null
            val n = numbered(q, f(q)).let { it.copy(aiAnswer = keepAiFlag(q, it)) }
            dao.upsert(n.copy(updatedAt = System.currentTimeMillis(), dirty = true, notebookPending = q.notebookPending, notebookSource = q.notebookSource))
            q
        } ?: return
        requestSync()
    }

    suspend fun review(id: String, r: Rating) = withContext(Dispatchers.IO) {
        val q = dao.get(id) ?: return@withContext
        val now = System.currentTimeMillis()
        val s = fsrs.review(q.card, r, now)
        dao.insertLog(ReviewLog(questionId = id, rating = r.g, at = now, elapsedDays = s.elapsedDays, intervalMs = s.intervalMs))
        val streak = if (r == Rating.Good || r == Rating.Easy) q.correctStreak + 1 else 0
        val th = prefs.archiveAfter
        val archive = !q.archived && th > 0 && streak >= th
        writeKeepingNotebook(q.withCard(s.card).copy(updatedAt = now, dirty = true, correctStreak = streak, archived = q.archived || archive))
        if (archive) notices.tryEmit("${q.ref} 连续答对 $streak 次，已归档")
        requestSync()
    }

    /** 封面图（或指定的一张）的缩略图；本地没有就从 Drive 取回。 */
    suspend fun loadThumb(q: Question, img: QImage? = q.coverImage): ImageBitmap? = withContext(Dispatchers.IO) {
        if (img == null) return@withContext null
        val f = ensureThumb(img) ?: return@withContext null
        runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull()
    }

    private suspend fun ensureThumb(img: QImage): java.io.File? = images.thumb(img.key) ?: run {
        val did = img.driveId ?: return null
        val st = cloud() ?: return null
        runCatching { images.saveThumbFromRemote(img.key, st.download(did)) }
        images.thumb(img.key)
    }

    /** 一道题所有图片的字节（按 题干→我的解法→标准解答），本地没有的从 Drive 取；给 PDF / 笔记本。 */
    suspend fun imageBytes(q: Question, store: CloudStore? = null): List<Pair<String, ByteArray>> = withContext(Dispatchers.IO) {
        val st = store ?: if (q.imageList.any { images.bestLocalBytes(it.key) == null }) cloud() else null
        q.imageList.sortedBy { QImage.groups.indexOf(it.group) }.mapNotNull { img ->
            val b = images.bestLocalBytes(img.key) ?: img.driveId?.let { did -> st?.let { s -> runCatching { s.download(did) }.getOrNull() } }
            b?.let { QImage.label(img.group) to it }
        }
    }

    // ——————————————— 0.2.0：错因 / 归档 / 考试 ———————————————

    suspend fun setCauses(id: String, causes: String) = withContext(Dispatchers.IO) { touch(id) { it.copy(errorCause = causes) } }

    /** 手动归档 / 取消归档（取消时连续答对清零，免得马上又被自动归档）。 */
    suspend fun setArchived(id: String, on: Boolean) = withContext(Dispatchers.IO) {
        touch(id) { it.copy(archived = on, correctStreak = if (on) it.correctStreak else 0) }
    }

    val exams: List<Exam> get() = prefs.exams

    fun saveExam(e: Exam) {
        prefs.withMetaLock {
            val l = prefs.exams
            prefs.examsJson = Exam.encode(if (l.any { it.id == e.id }) l.map { if (it.id == e.id) e else it } else l + e)
        }
        requestSync()
    }

    fun deleteExam(id: String) { prefs.withMetaLock { prefs.examsJson = Exam.encode(prefs.exams.filter { it.id != id }) }; requestSync() }

    /** 桌面小组件刷新（没有放小组件时什么也不做）。 */
    fun refreshWidget() { scope.launch { runCatching { app.cuotiben.widget.CuotiWidget.refresh(ctx) } } }

    // ——————————————— 同步 ———————————————

    fun requestSync() {
        runCatching { enqueueSync() }.onFailure { android.util.Log.w("Repo", "requestSync failed", it) }
        refreshWidget()
    }

    private fun enqueueSync() {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("sync", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }

    suspend fun driveToken(): String? = if (!prefs.signedIn) null else GoogleAuth.token(ctx, GoogleAuth.DRIVE, prefs.account)

    /** 某个后端的存储；没配好 / 拿不到授权时返回 null。 */
    internal suspend fun cloudFor(backend: String): CloudStore? {
        cloudOverride?.let { return it(backend) }
        return when (backend) {
            Backends.GDRIVE -> driveToken()?.let { driveApi(it) }
            Backends.WEBDAV -> if (prefs.backendReady(Backends.WEBDAV)) VersionedStore(WebDavFolder(prefs.davUrl, prefs.davUser, prefs.davPass(), prefs.davFolder)) else null
            Backends.BAIDU -> if (prefs.backendReady(Backends.BAIDU)) VersionedStore(BaiduPanFolder(prefs.baiduToken(), app.cuotiben.BuildConfig.BAIDU_APP_DIR)) else null
            else -> null
        }
    }

    /** 当前后端的存储（取图片、删图片用）；拿不到返回 null。 */
    suspend fun cloud(): CloudStore? = if (!prefs.syncReady) null else runCatching { cloudFor(prefs.syncBackend) }.getOrNull()

    /** 测试用：按后端 id 给假的存储。 */
    internal var cloudOverride: ((String) -> CloudStore?)? = null

    /** 返回 true 表示需要稍后重试（网络、限流）。 */
    suspend fun syncNow(): Boolean {
      if (!prefs.syncReady) return false
      return syncLock.withLock {
        prefs.syncing = true
        val backend = prefs.syncBackend
        try {
            if (backend == Backends.GDRIVE && cloudOverride == null) {
                var token = driveToken() ?: throw NeedSignIn()
                try { syncAll(driveApi(token)) } catch (e: HttpError) {
                    if (e.code != 401) throw e
                    GoogleAuth.invalidate(ctx, token)
                    token = driveToken() ?: throw NeedSignIn()
                    syncAll(driveApi(token))
                }
            } else syncAll(cloudFor(backend) ?: throw NeedSignIn())
            prefs.lastSync = System.currentTimeMillis()
            prefs.syncError = ""
            false // 笔记本改为每日批量（NotebookWorker）与问助手时即时上传
        } catch (e: NeedSignIn) {
            prefs.syncError = if (backend == Backends.GDRIVE) "需要重新登录 Google 账号" else "${Backends.label(backend)}需要重新设置"; false
        } catch (e: CloudError) {
            prefs.syncError = e.friendly; e.retry
        } catch (e: HttpError) {
            prefs.syncError = e.friendly(); e.code == 429 || e.code >= 500
        } catch (e: java.io.IOException) {
            prefs.syncError = "网络不可用，稍后自动重试"; true
        } catch (e: Exception) {
            prefs.syncError = "同步出错：${e.javaClass.simpleName}"; false
        } finally { prefs.syncing = false }
      }
    }

    /** 换后端后先搬家、对上文件 id，再照常同步。 */
    private suspend fun syncAll(store: CloudStore) {
        if (prefs.relinkPending) {
            val from = prefs.migrateFrom
            if (from.isNotEmpty() && from != prefs.syncBackend) {
                val src = runCatching { cloudFor(from) }.getOrNull()
                    ?: throw CloudError("连不上原来的「${Backends.label(from)}」，数据还没搬过来（同步页里可以选不搬了）")
                migrateBetween(src, store)
            }
            prefs.migrateFrom = ""
            relink(store.list())
            prefs.relinkPending = false
        }
        syncDrive(store)
    }

    /**
     * 换同步后端。[migrate]：下次同步先把旧后端里的数据（题目、对话、图片）搬到新后端一次。
     * 本机数据不动；本机记的云端文件 id 在下次同步时对上新后端。
     */
    fun switchBackend(to: String, migrate: Boolean) {
        val from = prefs.syncBackend
        if (to == from) { requestSync(); return }
        prefs.syncBackend = to
        prefs.migrateFrom = if (migrate) from else ""
        prefs.relinkPending = true
        prefs.lastSync = 0L
        prefs.syncError = ""
        runCatching { if (prefs.syncReady) scheduleHourlySync(ctx) else cancelHourlySync(ctx) }
        requestSync()
    }

    /** 在 Drive 设置页点了登录：登录成功后换到 Drive（值 = 要不要搬旧数据）。 */
    var pendingDriveSwitch: Boolean? = null
    fun onDriveSignedIn() { val m = pendingDriveSwitch ?: return; pendingDriveSwitch = null; switchBackend(Backends.GDRIVE, m) }

    /** WebDAV 测试连接（能登上、文件夹能建）；通过后记下，返回用时毫秒。 */
    suspend fun testWebDav(): Long = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        davFactory(prefs.davUrl, prefs.davUser, prefs.davPass(), prefs.davFolder.ifBlank { WebDavFolder.DEFAULT_FOLDER }).check()
        prefs.davOk = true
        (System.nanoTime() - t0) / 1_000_000
    }
    internal var davFactory: (String, String, String, String) -> WebDavFolder = { u, user, pass, folder -> WebDavFolder(u, user, pass, folder) }

    /** 百度网盘授权回来的令牌（[expiresSec] 秒后过期）。 */
    fun saveBaiduToken(token: String, expiresSec: Long) {
        prefs.setBaiduToken(token)
        prefs.baiduExpires = System.currentTimeMillis() + expiresSec * 1000 - 60_000
    }

    /** 不搬了（旧后端连不上时）：只用本机数据。 */
    fun skipMigration() { prefs.migrateFrom = ""; requestSync() }

    /** 把 [src] 里 [dest] 没有（或更旧）的文件复制过去。返回复制了几个。 */
    internal suspend fun migrateBetween(src: CloudStore, dest: CloudStore): Int = withContext(Dispatchers.IO) {
        val have = dest.list().associateBy { it.name }
        var n = 0
        for (f in src.list()) {
            val known = f.name.startsWith("q_") || f.name.startsWith("img_") || f.name.startsWith("f_") || f.name.startsWith("fimg_") || f.name == MetaSync.FILE
            if (!known) continue
            val d = have[f.name]
            if (d != null && f.updatedAt <= d.updatedAt) continue
            dest.put(d?.id, f.name, Backends.mime(f.name), src.download(f.id), f.updatedAt)
            n++
        }
        n
    }

    /**
     * 本机记的云端 id 换成 [remote]（新后端）里的；新后端缺的记录标成待同步，缺的图片标成待上传（本机有原图才传得上去）。
     */
    internal suspend fun relink(remote: List<CloudFile>) = withContext(Dispatchers.IO) {
        val byName = remote.associateBy { it.name }
        for (q in dao.allIncludingDeleted()) {
            val rf = byName["q_${q.id}.json"]
            val imgs = q.imageList.map { img ->
                val r = byName["img_${img.key}.jpg"]
                if (r != null) img.copy(driveId = r.id, uploaded = true) else img.copy(driveId = null, uploaded = false)
            }
            val linked = withImages(q, imgs).copy(driveFileId = rf?.id, dirty = q.dirty || rf == null || rf.updatedAt < q.updatedAt)
            db.withTransaction {
                val now = dao.get(q.id) ?: return@withTransaction
                if (now.updatedAt == q.updatedAt) dao.upsert(linked.copy(notebookPending = now.notebookPending, notebookSource = now.notebookSource))
            }
        }
        editFree { list -> list.map { c ->
            val rf = byName["f_${c.id}.json"]
            c.copy(driveFileId = rf?.id, imageDriveId = byName["fimg_${c.id}.jpg"]?.id, dirty = c.dirty || rf == null || rf.updatedAt < c.updatedAt)
        } }
    }

    /** Drive 接口（测试里换成假的）。 */
    internal var driveApi: (String) -> DriveApi = { Drive(it) }

    /** 测试用：不经登录，直接拿 [api] 同步一次。 */
    internal suspend fun syncWith(api: DriveApi) = syncLock.withLock { syncAll(api) }

    private suspend fun syncDrive(drive: DriveApi) {
        val remote = drive.list()
        val byName = remote.associateBy { it.name }
        // 0.5.4：先拉科目/考试并合并（题目进来时科目已在列表里）
        val remap = pullMeta(drive, byName[MetaSync.FILE])
        val local = dao.allIncludingDeleted().associateBy { it.id }
        for (f in remote) {
            if (!f.name.startsWith("q_") || !f.name.endsWith(".json")) continue
            val id = f.name.removePrefix("q_").removeSuffix(".json")
            val l = local[id]
            if (l == null || f.updatedAt > l.updatedAt) {
                val dec = Codec.decode(JSONObject(String(drive.download(f.id))), l)
                // 图片的云端 id 以这个后端的列表为准（记录可能是从别的后端搬过来的）
                val q = dec.q.let { d -> if (d.imageList.isEmpty()) d else withImages(d, d.imageList.map { img -> byName["img_${img.key}.jpg"]?.let { r -> img.copy(driveId = r.id, uploaded = true) } ?: img }) }
                db.withTransaction {
                    // 笔记本状态只在本机有意义：取库里最新的（下载途中笔记本上传可能刚改过）
                    val fresh = dao.get(id)
                    dao.replaceWithLogs(q.copy(driveFileId = f.id, dirty = false,
                        notebookPending = fresh?.notebookPending ?: q.notebookPending,
                        notebookSource = fresh?.notebookSource ?: q.notebookSource), dec.logs)
                }
                dec.chat?.let { dao.replaceChat(id, it) }
                adoptSubject(q)
                val oldImgs = l?.imageList ?: emptyList()
                if (q.deleted) (oldImgs.map { it.key } + id).distinct().forEach { images.deleteAll(it) }
                else for (o in oldImgs) {
                    val n = q.imageList.firstOrNull { it.key == o.key }
                    if (n == null) images.deleteAll(o.key) else if (n.driveId != o.driveId) images.thumbFile(o.key).delete()
                }
            } else if (l.driveFileId == null) dao.upsert(l.copy(driveFileId = f.id))
        }
        // 同名科目并成一门：本机还挂在被并掉那门下的题挪过去；科目被别的设备删了的题把科目找回来
        migrateMerged(remap)
        adoptOrphans()
        // 拉下来的题没号或撞号：这一科按记录时间重排（各台设备算出来一样），随后一起传上去
        renumber()
        for (q in dao.dirty()) {
            val rf = byName["q_${q.id}.json"]
            if (rf != null && rf.updatedAt > q.updatedAt) continue
            var cur = q
            var uploadedNow = emptyMap<String, String>() // key → driveId
            if (q.deleted) {
                q.imageList.forEach { img -> img.driveId?.let { drive.delete(it) }; images.deleteAll(img.key) }
                images.deleteAll(q.id)
                cur = cur.copy(imageDriveId = null, imageUploaded = false, images = if (q.images.isEmpty()) "" else "[]", hasImage = false)
            } else if (q.imageList.any { !it.uploaded }) {
                val up = HashMap<String, String>()
                val imgs = q.imageList.map { img ->
                    if (img.uploaded) return@map img
                    val pf = images.pendingFile(img.key)
                    if (!pf.exists()) return@map img
                    val did = drive.put(img.driveId ?: byName["img_${img.key}.jpg"]?.id, "img_${img.key}.jpg", "image/jpeg", pf.readBytes(), q.updatedAt)
                    up[img.key] = did
                    if (!prefs.notebookEnabled || !cur.notebookPending) images.deletePending(img.key)
                    img.copy(driveId = did, uploaded = true)
                }
                uploadedNow = up
                cur = withImages(cur, imgs)
            }
            val fid = drive.put(cur.driveFileId ?: rf?.id, "q_${q.id}.json", "application/json", Codec.toJson(cur, dao.logsFor(q.id), dao.chatFor(q.id)).toString().toByteArray(), cur.updatedAt)
            db.withTransaction {
                // 上传途中题目可能又被编辑（或笔记本刚上传完）：在最新的一行上只改图片的上传状态和 driveFileId
                val now = dao.get(q.id) ?: return@withTransaction
                val merged = if (uploadedNow.isEmpty()) now else withImages(now, now.imageList.map { i -> uploadedNow[i.key]?.let { i.copy(driveId = it, uploaded = true) } ?: i })
                dao.upsert(merged.copy(dirty = now.updatedAt != q.updatedAt, driveFileId = fid))
            }
        }
        // 题目（含存成错题后挪过去的对话）先同步，再同步随手问
        syncFree(drive, remote, byName)
        pushMeta(drive, byName[MetaSync.FILE])
    }

    // ——————————————— 0.5.4：科目、考试同步 ———————————————

    /** 把 [remote] 合并进本机科目/考试并落地；返回同名合并的 id 映射（被并掉 → 留下）。 */
    private fun mergeMeta(remote: MetaDoc): Map<String, String> {
        val m = prefs.withMetaLock {
            val m = MetaSync.merge(prefs.metaDoc(), remote, prefs.clock())
            if (m.localChanged) prefs.applyMetaDoc(m.doc)
            m
        }
        if (m.remoteChanged) prefs.metaDirty = true
        if (MetaSync.liveSubjects(m.doc).isNotEmpty() && !prefs.subjectsSetupDone) prefs.subjectsSetupDone = true
        if (prefs.lastSubjectId.isNotEmpty() && subjectById(prefs.lastSubjectId) == null) prefs.lastSubjectId = m.remap[prefs.lastSubjectId]?.takeIf { subjectById(it) != null } ?: ""
        if (m.localChanged) {
            refreshWidget()
            // 别的设备改了提醒时间 / 开关：按新设置重排
            runCatching { app.cuotiben.Reminder.schedule(ctx) }
        }
        return m.remap
    }

    /** 云端没有设置文件（第一次）：标脏，结束时把本机全部传上去。 */
    private fun pullMeta(store: CloudStore, f: CloudFile?): Map<String, String> {
        if (f == null) { prefs.metaDirty = true; return emptyMap() }
        // 文件坏了（看不懂）：当作没有，用本机的覆盖上去
        val doc = runCatching { MetaSync.fromJson(JSONObject(String(store.download(f.id)))) }
            .getOrElse { e -> if (e is java.io.IOException) throw e; prefs.metaDirty = true; return emptyMap() }
        return mergeMeta(doc)
    }

    private fun pushMeta(store: CloudStore, f: CloudFile?) {
        if (!prefs.metaDirty && f != null) return
        val rev = prefs.metaRev
        val body = MetaSync.encode(prefs.metaDoc()).toByteArray()
        // 修改时间要比云端那份新（按文件名记时间的后端靠它挑最新版本）
        val ts = maxOf(System.currentTimeMillis(), (f?.updatedAt ?: 0L) + 1)
        store.put(f?.id, MetaSync.FILE, "application/json", body, ts)
        if (prefs.metaRev == rev) prefs.metaDirty = false
    }

    /** 同名科目合并后：挂在被并掉那门下的题挪到留下的那门（取那一科的下一个号），笔记本映射、上次用的科目跟着走。 */
    private suspend fun migrateMerged(remap: Map<String, String>) {
        if (remap.isEmpty()) return
        val now = System.currentTimeMillis()
        val qs = dao.allIncludingDeleted().filter { !it.deleted && it.subjectId in remap }.sortedWith(compareBy<Question>({ it.createdAt }, { it.id }))
        for (q in qs) {
            val to = subjectById(remap.getValue(q.subjectId)) ?: continue
            val mirrored = q.notebookPending || q.notebookSource != null
            dao.upsert(numbered(q, q.copy(subjectId = to.id, subject = to.name, updatedAt = maxOf(now, q.updatedAt + 1), dirty = true)).copy(
                notebookPending = prefs.notebookEnabled && mirrored, notebookSource = if (prefs.notebookEnabled && mirrored) null else q.notebookSource))
        }
        val map = JSONObject(prefs.notebookMap); val meta = JSONObject(prefs.notebookMeta)
        for ((from, to) in remap) {
            if (map.has(from) && !map.has(to)) { map.put(to, map.get(from)); meta.opt(from)?.let { meta.put(to, it) } }
            map.remove(from); meta.remove(from)
        }
        prefs.notebookMap = map.toString(); prefs.notebookMeta = meta.toString()
        remap[prefs.lastSubjectId]?.let { prefs.lastSubjectId = it }
    }

    /** 题目的科目不在列表里（别的设备删了科目、这台离线时又记了题）：把科目找回来，题不丢。 */
    private suspend fun adoptOrphans() {
        val ids = prefs.subjects.map { it.id }.toSet()
        for (q in dao.all()) if (q.subjectId.isNotEmpty() && q.subjectId !in ids) adoptSubject(q)
    }

    /** 随手问的同步：拉下比本机新的（含墓碑），再推本机改过的。见 [FreeChat]。 */
    private suspend fun syncFree(drive: DriveApi, remote: List<DriveFile>, byName: Map<String, DriveFile>) {
        for (f in remote) {
            if (!f.name.startsWith("f_") || !f.name.endsWith(".json")) continue
            val id = f.name.removePrefix("f_").removeSuffix(".json")
            if (!FreeChat.isFree(id)) continue
            val l = allFreeChats.firstOrNull { it.id == id }
            if (l != null && f.updatedAt <= l.updatedAt) {
                if (l.driveFileId == null) editFree { list -> list.map { if (it.id == id) it.copy(driveFileId = f.id) else it } }
                continue
            }
            val (r, msgs) = FreeChat.fromJson(JSONObject(String(drive.download(f.id))))
            if (r.id != id) continue
            applyFree(r.copy(driveFileId = f.id, dirty = false, imageDriveId = byName["fimg_${id}.jpg"]?.id ?: r.imageDriveId), msgs, imageBytes = null, drive = drive)
        }
        for (c in allFreeChats.filter { it.dirty }) {
            val rf = byName["f_${c.id}.json"]
            if (rf != null && rf.updatedAt > c.updatedAt) continue
            var cur = c
            if (c.deleted) {
                c.imageDriveId?.let { drive.delete(it) }
                byName["fimg_${c.id}.jpg"]?.let { if (it.id != c.imageDriveId) drive.delete(it.id) }
                cur = cur.copy(imageDriveId = null)
            } else if (c.image != null && c.imageDriveId == null) {
                val file = java.io.File(c.image)
                if (file.exists()) cur = cur.copy(imageDriveId = drive.put(byName["fimg_${c.id}.jpg"]?.id, "fimg_${c.id}.jpg", "image/jpeg", file.readBytes(), c.updatedAt))
            }
            val body = FreeChat.toJson(cur, if (cur.deleted) emptyList() else dao.chatFor(c.id)).toString().toByteArray()
            val fid = drive.put(cur.driveFileId ?: rf?.id, "f_${c.id}.json", "application/json", body, cur.updatedAt)
            // 上传途中又聊了/删了：只记下文件 id，仍留着 dirty 下次再传
            editFree { list -> list.map { if (it.id != c.id) it else it.copy(driveFileId = fid, imageDriveId = cur.imageDriveId, dirty = it.updatedAt != c.updatedAt) } }
        }
    }

    /**
     * 收到一串随手问（Drive 或备份）：墓碑 → 删掉本机消息和照片；否则替换消息、取照片（[imageBytes] 或从 Drive 下载）。
     * [r] 已带好 dirty / driveFileId。
     */
    private suspend fun applyFree(r: FreeChat, msgs: List<ChatMsg>, imageBytes: ByteArray?, drive: DriveApi?) {
        val local = allFreeChats.firstOrNull { it.id == r.id }
        val file = java.io.File(freeDir, "${r.id}.jpg")
        if (r.deleted) {
            dao.deleteChatFor(r.id)
            local?.image?.let { java.io.File(it).delete() }; file.delete()
            chatError.remove(r.id)
            editFree { list -> list.filter { it.id != r.id } + r.copy(image = null, text = "") }
            return
        }
        val localDid = local?.imageDriveId
        var path: String? = local?.image?.takeIf { java.io.File(it).exists() && localDid == r.imageDriveId && imageBytes == null }
        if (path == null && imageBytes != null) path = runCatching { file.writeBytes(imageBytes); file.path }.getOrNull()
        if (path == null && r.imageDriveId != null && drive != null)
            path = runCatching { file.writeBytes(drive.download(r.imageDriveId)); file.path }.getOrNull()
        dao.replaceChat(r.id, msgs)
        editFree { list -> listOf(r.copy(image = path)) + list.filter { it.id != r.id } }
    }

    /** 照片在 Drive 上但本机没有（同步时没下载成）：现在下载。 */
    private suspend fun ensureFreeImage(id: String): String? {
        val c = freeChat(id) ?: return null
        c.image?.takeIf { java.io.File(it).exists() }?.let { return it }
        val did = c.imageDriveId ?: return null
        val st = cloud() ?: return null
        val file = java.io.File(freeDir, "$id.jpg")
        return runCatching { file.writeBytes(st.download(did)); file.path }.getOrNull()?.also { p ->
            editFree { list -> list.map { if (it.id == id) it.copy(image = p) else it } }
        }
    }

    /** 换图片列表，同步更新旧版单图字段（封面图）。 */
    private fun withImages(q: Question, imgs: List<QImage>): Question {
        val cover = imgs.firstOrNull { it.group == QImage.Q } ?: imgs.firstOrNull()
        return q.copy(images = QImage.encode(imgs), hasImage = imgs.isNotEmpty(), imageDriveId = cover?.driveId, imageUploaded = imgs.all { it.uploaded })
    }

    // ——————————————— 笔记本 ———————————————

    private val nbLock = Mutex()

    /** 笔记本接口（测试里换成假的）；拿不到授权时返回 null。 */
    internal var notebookApi: suspend () -> NbApi? = {
        GoogleAuth.token(ctx, GoogleAuth.NOTEBOOK, prefs.account)?.let { NotebookApi(it, prefs.gcpProject) }
    }

    /** 一批题合成笔记本 PDF（Robolectric 没有 PdfDocument，测试里换掉）。 */
    internal var notebookPdf: (List<Question>, String, Set<String>, Map<String, List<Pair<String, ByteArray>>>) -> ByteArray = { qs, title, revised, imgs ->
        java.io.ByteArrayOutputStream().also {
            app.cuotiben.export.PdfExporter.write(it, qs, true, images, title, onePerPage = true, revisedIds = revised, imagesOf = { q -> imgs[q.id] ?: emptyList() })
        }.toByteArray()
    }

    /** 第 n 本：「错题本 · 高等数学」「错题本 · 高等数学 (2)」…（[sid] 为科目 id，用当前名字命名） */
    private fun nbDisplay(sid: String, n: Int = 1) = "错题本 · ${subjectById(sid)?.name ?: sid}" + if (n > 1) " ($n)" else ""

    private fun meta(subject: String): JSONObject = JSONObject(prefs.notebookMeta).optJSONObject(subject) ?: JSONObject()
    private fun setMeta(subject: String, name: String, idx: Int, count: Int) {
        prefs.notebookMap = JSONObject(prefs.notebookMap).put(subject, name).toString()
        prefs.notebookMeta = JSONObject(prefs.notebookMeta).put(subject, JSONObject().put("idx", idx).put("count", count)).toString()
    }

    /** 当前科目（按 id）该用的笔记本：没有就找/建；满 [NB_ROTATE_AT] 个来源就新建下一本。 */
    private suspend fun ensureNotebook(api: NbApi, subject: String): String {
        var name = JSONObject(prefs.notebookMap).optString(subject).takeIf { it.isNotEmpty() }
        if (name == null || !meta(subject).has("idx")) {
            val owned = api.listOwned()
            var n = 1; var found: String? = null; var foundIdx = 1
            while (n < 1000) { val nm = owned[nbDisplay(subject, n)] ?: break; found = nm; foundIdx = n; n++ }
            if (found == null && name != null) { found = name; foundIdx = 1 } // 旧版建的，名字被改过
            if (found != null) setMeta(subject, found, foundIdx, api.sourceCount(found) ?: 0)
            else setMeta(subject, api.create(nbDisplay(subject)), 1, 0)
            name = JSONObject(prefs.notebookMap).getString(subject)
        }
        val m = meta(subject)
        if (m.optInt("count") >= NB_ROTATE_AT) {
            val idx = m.optInt("idx", 1) + 1
            val title = nbDisplay(subject, idx)
            val next = api.findByName(title) ?: api.create(title)
            setMeta(subject, next, idx, api.sourceCount(next) ?: 0)
            return next
        }
        return name!!
    }

    private fun bumpCount(subject: String) {
        val m = meta(subject)
        setMeta(subject, JSONObject(prefs.notebookMap).getString(subject), m.optInt("idx", 1), m.optInt("count") + 1)
    }

    /** [subject] = 科目 id：这门科目「现在往里传」的那本（换本后不一定是某道题所在的那本）。 */
    fun notebookUrl(subject: String): String? {
        val name = JSONObject(prefs.notebookMap).optString(subject).takeIf { it.isNotEmpty() } ?: return null
        return notebookUrlOf(name)
    }

    /** 某本笔记本（notebooks/ID）的网页地址。 */
    fun notebookUrlOf(notebook: String): String = prefs.notebookUrlTemplate.replace("{id}", notebook.removePrefix("notebooks/"))

    /** 笔记本被删了（404）：只忘掉这门科目的映射，下次重新找/建。 */
    private fun forgetNotebook(subject: String) {
        prefs.notebookMap = JSONObject(prefs.notebookMap).apply { remove(subject) }.toString()
        prefs.notebookMeta = JSONObject(prefs.notebookMeta).apply { remove(subject) }.toString()
    }

    private fun notebookHome(): String =
        prefs.notebookUrlTemplate.substringBefore("/notebook/{id}").substringBefore("{id}").trimEnd('/').ifEmpty { "https://notebook.google.com" }

    fun markdown(q: Question): String = buildString {
        append("# 错题 No. ${q.serial} · ${q.subject}\n\n")
        append("题目 id：${q.id}\n\n")
        append("记录日期：${day(q.createdAt)}\n\n")
        if (q.text.isNotBlank()) append("## 题目\n${q.text}\n\n") else append("## 题目\n（见同名图片来源）\n\n")
        if (q.wrongAnswer.isNotBlank()) append("## 我的错解\n${q.wrongAnswer}\n\n")
        if (q.correctAnswer.isNotBlank()) append(if (q.aiAnswer) "## 正确答案（AI 参考答案，未经核对）\n" else "## 正确答案\n").append("${q.correctAnswer}\n\n")
        if (q.note.isNotBlank()) append("## 笔记\n${q.note}\n\n")
        if (q.knowledgeList.isNotEmpty()) append("知识点：${q.knowledgeList.joinToString("、")}\n\n")
        if (q.causeList.isNotEmpty()) append("错因：${q.causeList.joinToString("、")}\n\n")
        if (q.tagList.isNotEmpty()) append("标签：${q.tagList.joinToString("、")}\n")
    }

    /**
     * 批量上传：把排队的题（新题 + 修订）按学科合成一份 PDF 来源（每题一页），一个学科一天一份。
     * [subject] 为 null 时处理全部学科（每日任务）；否则只处理该学科，并保证该学科的笔记本存在（问助手用）。
     * 返回 true = 需要稍后重试。
     */
    suspend fun flushNotebook(subject: String? = null): Boolean = withContext(Dispatchers.IO) {
      nbLock.withLock {
        // 按科目 id 分组（极少数还没补 id 的旧题按名字找）
        val pending = dao.notebookPending().map { if (it.subjectId.isEmpty()) it.copy(subjectId = ensureSubject(it.subject).id) else it }
            .filter { subject == null || it.subjectId == subject }
        if (pending.isEmpty() && subject == null) { prefs.notebookError = ""; return@withLock false }
        val api = notebookApi()
        if (api == null) { prefs.notebookError = "笔记本需要重新授权（在「我的」里点一下授权）"; return@withLock false }
        try {
            val subjects = (listOfNotNull(subject) + pending.map { it.subjectId }).distinct()
            val driveTok = if (pending.any { q -> q.imageList.any { images.bestLocalBytes(it.key) == null } }) cloud() else null
            for (s in subjects) {
                var nb = ensureNotebook(api, s)
                val qs = pending.filter { it.subjectId == s }.sortedBy { it.serial }
                if (qs.isEmpty()) continue
                val imgs = qs.filter { it.imageList.isNotEmpty() }.associate { q -> q.id to imageBytes(q, driveTok) }
                val revised = qs.filter { it.notebookSource != null }.map { it.id }.toSet()
                val title = "${subjectById(s)?.name ?: qs.first().subject} 错题 ${day(System.currentTimeMillis())} (${qs.size}题)" + if (revised.isNotEmpty()) " · ${revised.size}题修订" else ""
                val pdf = notebookPdf(qs, title, revised, imgs)
                val src = try { api.addFile(nb, title, pdf, "application/pdf") } catch (e: HttpError) {
                    if (e.code == 404) {
                        // 映射里的笔记本被删了：只忘掉这门科目的，找/建一本再传一次
                        forgetNotebook(s)
                        nb = ensureNotebook(api, s)
                    } else {
                        // 笔记本来源满了：标满、换下一本再传一次
                        if (e.code == 429 || e.code >= 500 || !e.body.contains("limit", ignoreCase = true)) throw e
                        val m = meta(s); setMeta(s, nb, m.optInt("idx", 1), NB_ROTATE_AT)
                        nb = ensureNotebook(api, s)
                    }
                    api.addFile(nb, title, pdf, "application/pdf")
                }
                // 没拿到来源编号就不算传上去（NotebookApi 会抛 NbError；假接口/旧接口返回空时这里兜底）
                if (!NbSource.isSourceName(src)) throw NbError("上传后笔记本没返回来源编号，这道题没算上传成功")
                bumpCount(s)
                for (q in qs) {
                    q.imageList.filter { it.uploaded }.forEach { images.pendingFile(it.key).delete() }
                    val latest = dao.get(q.id) ?: continue
                    // 上传途中内容又被改过：留在队列，下一批作为修订。只比内容——Drive 同步改图片的上传状态（driveId/uploaded）不算修改
                    val editedMeanwhile = notebookContentChanged(q, latest)
                    dao.setNotebookState(q.id, editedMeanwhile, src)
                }
            }
            prefs.notebookError = ""
            false
        } catch (e: HttpError) {
            if (e.code == 404) { prefs.notebookMap = "{}"; prefs.notebookMeta = "{}" } // 笔记本被删了：下次重建
            prefs.notebookError = "笔记本：" + e.friendly()
            e.code == 429 || e.code >= 500
        } catch (e: NbError) {
            prefs.notebookError = "笔记本：" + e.message; false
        } catch (e: java.io.IOException) {
            prefs.notebookError = "笔记本：网络不可用，稍后自动重试"; true
        }
      }
    }

    /** 正在进行的「问助手」（题目 id）：连点或两处同时点时只传一次。 */
    private val askingIds = java.util.Collections.synchronizedSet(HashSet<String>())

    class Ask(val prompt: String, val url: String, val message: String, val needAuth: Boolean = false, val busy: Boolean = false)

    /**
     * 提示词：点名来源标题（笔记本里显示的名字）和 PDF 每页抬头印的「No. N  科目」，并附上整道题——
     * 笔记本没检索到这一页时也能照着答。
     */
    fun askPrompt(q: Question, sourceTitle: String? = null): String = buildString {
        val head = "No. ${q.serial}  ${q.subject}".trim()
        // 0.5.3 起每科独立编号；早先传上去的 PDF 抬头印的是旧的全局编号，一并写上，再带上题目 id（新 PDF 每页印着 id 前 8 位）
        val legacy = q.legacySerial.takeIf { it > 0 && it != q.serial && q.notebookSource != null }
        val alt = if (legacy != null) "或「No. $legacy  ${q.subject}」（旧编号）" else ""
        val ref = "${q.subject} 错题 No. ${q.serial}，题目 id ${q.id.take(8)}"
        if (!sourceTitle.isNullOrBlank()) append("请看笔记本来源「$sourceTitle」里抬头印着「$head」$alt 的那一页（$ref），帮我：\n")
        else append("请在笔记本来源里找抬头印着「$head」$alt 的那一页（$ref），帮我：\n")
        append("1. 指出我的错解错在哪里；2. 给出正确思路与关键步骤；3. 总结考查的知识点和易错点。\n")
        append("如果来源里没找到这一页，就以下面附的题目内容为准：\n\n")
        append(markdown(q))
    }

    /** 上传后等笔记本读完来源（测试里调短）。 */
    internal var nbPollEveryMs = 3_000L
    internal var nbPollTimeoutMs = 60_000L

    /**
     * 等来源处理完：ACTIVE / FAILED 就返回；超时返回最后一次看到的状态（多半是 PROCESSING）；
     * 来源不见了返回 null；网络出错返回 [last]。
     */
    private suspend fun waitForSource(api: NbApi, last: NbSource, progress: suspend (String) -> Unit): NbSource? {
        var cur: NbSource = last
        if (cur.ready || cur.failed) return cur
        progress("笔记本正在读这道题…")
        val deadline = System.currentTimeMillis() + nbPollTimeoutMs
        while (System.currentTimeMillis() < deadline) {
            delay(nbPollEveryMs)
            cur = try { api.getSource(cur.name) ?: return null } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; return cur }
            if (cur.ready || cur.failed) return cur
        }
        return cur
    }

    /**
     * 「问助手」：记住这道题（供分享回来时挂接）；确认这道题真的在笔记本里（没有就传），等笔记本读完，
     * 返回这道题所在那本笔记本的网页地址。[progress] 报进度（「正在把题放进笔记本…」「笔记本正在读这道题…」）。
     */
    suspend fun askAssistant(q: Question, progress: suspend (String) -> Unit = {}): Ask = withContext(Dispatchers.IO) {
        if (!askingIds.add(q.id)) return@withContext Ask(askPrompt(q), "", "正在上传这道题，稍等…", busy = true)
        try { askOnce(q, progress) } finally { askingIds.remove(q.id) }
    }

    private suspend fun askOnce(q: Question, progress: suspend (String) -> Unit): Ask {
        prefs.lastAskId = q.id
        if (!prefs.notebookAuthorized) return Ask(askPrompt(q), notebookHome(), "提示词已复制；先授权笔记本，授权后再点一次「问助手」", needAuth = true)
        val cur = dao.get(q.id) ?: q
        val sid = cur.subjectId.ifEmpty { ensureSubject(cur.subject).id }
        val api = notebookApi()
            ?: return Ask(askPrompt(cur), notebookHome(), "提示词已复制；笔记本需要重新授权（在「我的」里点一下授权）", needAuth = true)

        // 记着「已在笔记本里」：先到笔记本里核实（记录可能来自别的手机/备份、旧版的 "ok"、或笔记本已删/已换本）
        var note = ""
        val known = cur.notebookSource
        if (known != null && !cur.notebookPending) {
            if (NbSource.isSourceName(known)) {
                val info = try { api.getSource(known) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    // 核实不了（网络/授权）：不重复上传，打开记录里那本
                    return Ask(askPrompt(cur), notebookUrlOf(NbSource.notebookOf(known)), "提示词已复制；暂时没法确认这道题还在笔记本里（${(e as? HttpError)?.friendly() ?: "网络不可用"}），先打开它所在的笔记本")
                }
                when {
                    info == null -> note = "笔记本里找不到这道题了，已重新上传。"
                    info.failed -> note = "上次笔记本没读成这道题，已重新上传。"
                    else -> {
                        val r = waitForSource(api, info, progress)
                        val url = notebookUrlOf(info.notebook)
                        return when {
                            r == null -> Ask(askPrompt(cur), url, "提示词已复制；这道题在笔记本里的来源刚刚不见了，再点一次会重新上传").also { dao.setNotebookState(cur.id, true, null) }
                            r.failed -> Ask(askPrompt(cur, r.displayName), url, "提示词已复制；笔记本没读成这道题（${r.error.ifEmpty { "处理失败" }}），已排队重传，可以先把提示词贴进去问").also { dao.setNotebookState(cur.id, true, null) }
                            r.ready -> Ask(askPrompt(cur, r.displayName), url, "这道题已在笔记本里，提示词已复制")
                            else -> Ask(askPrompt(cur, r.displayName), url, "提示词已复制；笔记本还在读这道题，可能要再等一分钟才问得到")
                        }
                    }
                }
            }
            // 走到这里：来源不见了 / 读失败了 / 旧版记的 "ok" 之类核实不了 → 重新排队上传
            dao.setNotebookState(cur.id, true, null)
        } else if (!cur.notebookPending) dao.setNotebookState(cur.id, true, cur.notebookSource)

        progress("正在把题放进笔记本…")
        val before = dao.get(cur.id)?.notebookSource
        flushNotebook(sid)
        val after = dao.get(cur.id) ?: cur
        val src = after.notebookSource
        // 这次真的传上去了 = 拿到了一个新的来源编号
        val uploaded = NbSource.isSourceName(src) && src != before
        if (!uploaded || src == null) {
            val url = notebookUrl(sid)
            val why = prefs.notebookError.ifEmpty { "未知原因" }
            return if (url == null) Ask(askPrompt(after), notebookHome(), "提示词已复制；笔记本没建成（$why），先打开首页")
            else Ask(askPrompt(after), url, "提示词已复制；这道题还没传上去：$why")
        }
        val url = notebookUrlOf(NbSource.notebookOf(src))
        val first = try { api.getSource(src) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; null }
            ?: NbSource(src, "", NbSource.PROCESSING)
        val r = waitForSource(api, first, progress) ?: first
        return when {
            r.failed -> {
                dao.setNotebookState(cur.id, true, null)
                Ask(askPrompt(after, r.displayName), url, "提示词已复制；传上去了，但笔记本没读成这道题（${r.error.ifEmpty { "处理失败" }}），已排队重传。可以先把提示词贴进去问（里面带着整道题）")
            }
            r.ready -> Ask(askPrompt(after, r.displayName), url, note + "已放进笔记本，提示词已复制，粘贴到对话框即可")
            else -> Ask(askPrompt(after, r.displayName), url, note + "已传上去，笔记本还在读这道题，可能要等一分钟再问；提示词已复制")
        }
    }

    /** 分享进来的回答文字 → 挂到最近一次「问助手」的题目上。返回题目 id。 */
    suspend fun attachShared(text: String): String? = withContext(Dispatchers.IO) {
        val id = prefs.lastAskId.takeIf { it.isNotEmpty() } ?: return@withContext null
        val q = dao.get(id) ?: return@withContext null
        if (q.deleted) return@withContext null
        val stamp = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date())
        touch(id) { it.copy(assistant = (if (it.assistant.isBlank()) "" else it.assistant + "\n\n") + "【$stamp】\n" + text.trim()) }
        id
    }

    // ——————————————— 自定义 AI ———————————————

    private fun ai() = AiClient(prefs.aiBaseUrl, prefs.aiKey(), prefs.aiModel)
    /** 封面图（看图模型才发），给归类/识别知识点用。 */
    private fun imgB64(q: Question): String? = if (!prefs.aiVision) null
        else q.coverImage?.let { images.smallJpeg(it.key) }?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

    private fun questionText(q: Question) = buildString {
        append("学科：${q.subject}\n")
        append("题目：${q.text.ifBlank { "（见图片）" }}\n")
        if (q.wrongAnswer.isNotBlank()) append("学生的错误答案：${q.wrongAnswer}\n")
        if (q.correctAnswer.isNotBlank()) append(if (q.aiAnswer) "参考答案（AI 生成，未经核对）：" else "正确答案：").append("${q.correctAnswer}\n")
        if (q.note.isNotBlank()) append("学生笔记：${q.note}\n")
        if (q.causeList.isNotEmpty()) append("学生自己标的错因：${q.causeList.joinToString("、")}\n")
    }

    // ——————————————— 助手对话 ———————————————

    fun chat(id: String): Flow<List<ChatMsg>> = dao.observeChat(id)
    /** 正在生成的回答（题目 id → 已收到的文字）。有键 = 正在生成。 */
    val chatLive = androidx.compose.runtime.mutableStateMapOf<String, String>()
    /** 上一次失败的原因（题目 id → 中文）。 */
    val chatError = androidx.compose.runtime.mutableStateMapOf<String, String>()

    /** 附给助手的图（看图模型才发）：题干→我的解法→标准解答，最多 3 张。 */
    private suspend fun chatImages(q: Question): List<String> = if (!prefs.aiVision) emptyList() else
        q.imageList.sortedBy { QImage.groups.indexOf(it.group) }.take(3).mapNotNull { img ->
            ensureThumb(img)
            images.smallJpeg(img.key)?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        }

    /**
     * 发一条消息（[kind] 为快捷芯片的种类，自由输入为空）。用户消息立即存进题目；回答在后台流式生成，
     * 生成完存进题目并随题目同步。离开页面也会继续生成。
     */
    fun sendChat(id: String, text: String, kind: String = "") {
        val t = text.trim()
        if (t.isEmpty() || chatLive.containsKey(id)) return
        generate(id, ChatMsg(questionId = id, role = "user", content = t, at = System.currentTimeMillis(), kind = kind))
    }

    /** 上次没生成成功：不重复存用户消息，直接再生成一次。 */
    fun retryChat(id: String) { if (!chatLive.containsKey(id)) generate(id, null) }

    private fun generate(id: String, userMsg: ChatMsg?) {
        chatError.remove(id)
        chatLive[id] = ""
        val ctx = app.cuotiben.assist.AgentContext(id, if (FreeChat.isFree(id)) null else id)
        scope.launch {
            try {
                val free = FreeChat.isFree(id)
                val q = dao.get(id) ?: freeQuestion(id) ?: return@launch
                if (userMsg != null) { dao.insertChat(userMsg); if (free) touchFree(id) }
                val history = dao.chatFor(id)
                val last = history.lastOrNull()
                if (last == null || last.role != "user") return@launch
                val kind = last.kind
                val imgs = if (free) freeImages(id) else chatImages(q)
                // 0.4.0：助手能调用工具操作 App；接口不支持工具时退回普通聊天（按「地址|模型」记住）
                val tools = if (toolsSupported()) app.cuotiben.assist.AppTools(this@Repo, RepoAgentHost(ctx), ctx) else null
                val info = if (tools != null) agentInfo(q, free) else null
                fun live(t: String) { chatLive[id] = t; if (ctx.chatId != id) chatLive[ctx.chatId] = t }
                suspend fun run(images: List<String>) = app.cuotiben.assist.Agent(chatModel(), tools).run(
                    chatMessages(q, history, images, free, info), allowGenericFallback = images.isEmpty(),
                    onText = { live(it) },
                    onInterim = { t -> ctx.persisted++; dao.insertChat(ChatMsg(questionId = ctx.chatId, role = "assistant", content = t.trim(), at = System.currentTimeMillis())); live("") },
                    onAction = { a -> ctx.executed++; insertActionLine(ctx.chatId, a) },
                    onToolsRejected = { markToolsUnsupported() },
                )
                val res = try { run(imgs) } catch (e: HttpError) {
                    // 模型不支持看图：去掉图片再试一次（还没执行过任何操作时才重来，免得做两遍）
                    val visionRejected = imgs.isNotEmpty() && ctx.executed == 0 && ctx.persisted == 0 && e.code in 400..499 && e.code != 401 && e.code != 403 && e.code != 429
                    if (!visionRejected) throw e
                    live("")
                    run(emptyList())
                }
                var reply = res.text.trim()
                if (res.hitCap) reply = (reply + "\n\n（这次要做的步骤太多，先停在这里；要继续就再说一声。）").trim()
                if (reply.isEmpty() && ctx.executed == 0 && ctx.persisted == 0) throw java.io.IOException("助手没有返回内容")
                val target = ctx.chatId
                if (reply.isNotEmpty()) dao.insertChat(ChatMsg(questionId = target, role = "assistant", content = reply, at = System.currentTimeMillis(), kind = if (target == id) kind else ""))
                if (FreeChat.isFree(target)) touchFree(target)
                else if (kind == CHAT_SIMILAR && target == id && reply.isNotEmpty()) touch(target) { it.copy(similar = reply) } else touch(target) { it }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                chatError[ctx.chatId] = when {
                    e is HttpError && e.code == 401 -> "接口拒绝了密钥（401），检查 API Key"
                    e is HttpError && e.code == 404 -> "接口地址或模型名不对（404）"
                    e is HttpError -> e.friendly()
                    e is java.io.IOException -> "连不上助手：" + (e.message ?: "网络不可用").take(60)
                    else -> "出错了：" + (e.message ?: e.javaClass.simpleName).take(60)
                }
            } finally { chatLive.remove(id); chatLive.remove(ctx.chatId); agentConfirms.remove(id); agentConfirms.remove(ctx.chatId) }
        }
    }

    // ——————————————— 0.5.0：讲题助手渠道 ———————————————

    /** 渠道探测用的客户端（测试里换成假的）。 */
    internal var probe: (String, String) -> AiProbe = { base, key -> AiProbe(base, key) }

    /** 新建一个空渠道，返回 id。 */
    fun newChannel(): String {
        val id = "ch-" + UUID.randomUUID().toString().take(8)
        prefs.upsertChannel(AiChannel(id, "", ""))
        return id
    }

    /** 调 /models 拿模型列表（已勾选的保留）。 */
    suspend fun fetchModels(channelId: String): List<String> = withContext(Dispatchers.IO) {
        val c = prefs.channel(channelId) ?: throw CloudError("渠道不存在")
        if (!c.baseUrl.startsWith("http")) throw CloudError("先填好 Base URL")
        if (prefs.channelKey(c.id).isEmpty()) throw CloudError("先填好 API Key")
        val l = probe(c.baseUrl, prefs.channelKey(c.id)).listModels()
        val now = prefs.channel(channelId) ?: c
        prefs.upsertChannel(now.copy(models = (l + now.enabled).distinct().sorted()))
        l
    }

    /** 测试连接：发一句很短的话量延迟；通了再顺便探测能不能调用工具、能不能看图。 */
    suspend fun testChannel(channelId: String): AiChannel = withContext(Dispatchers.IO) {
        val c = prefs.channel(channelId) ?: throw CloudError("渠道不存在")
        val model = c.usableModels.firstOrNull() ?: throw CloudError("先勾选至少一个模型")
        val p = probe(c.baseUrl, prefs.channelKey(c.id))
        val r = p.ping(model)
        var tools = c.tools; var vision = c.vision
        if (r.ok) {
            val t = p.ping(model, tools = true)
            tools = if (t.ok) true else if (t.rejected) false else tools
            val v = p.ping(model, imageB64 = probeImage())
            vision = if (v.ok) true else if (v.rejected) false else vision
        }
        val now = prefs.channel(channelId) ?: c
        val out = now.copy(ok = r.ok, latencyMs = r.latencyMs, error = r.error, tools = tools, vision = vision)
        prefs.upsertChannel(out)
        if (tools == true) {
            val keys = out.usableModels.map { out.baseUrl + "|" + it }.toSet()
            prefs.aiNoToolsJson = JSONArray(noToolsList().filter { it !in keys }).toString()
        }
        out
    }

    /** 探测看图用的一张 64×64 小图（JPEG，base64）。 */
    private fun probeImage(): String {
        val b = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        b.eraseColor(android.graphics.Color.rgb(200, 40, 40))
        val out = java.io.ByteArrayOutputStream()
        b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    // ——————————————— 0.4.0：助手操作 App（工具调用） ———————————————

    /** 助手用的模型（测试里换成假的）。 */
    internal var chatModel: () -> ChatModel = { ai() }

    private fun toolsKey() = prefs.aiBaseUrl + "|" + prefs.aiModel
    /** 0.5.0：渠道里手动关掉了「工具调用」也算不支持。 */
    private fun channelNoTools() = prefs.currentChannel?.tools == false
    private fun noToolsList(): List<String> = runCatching { JSONArray(prefs.aiNoToolsJson).let { a -> (0 until a.length()).map { a.optString(it) } } }.getOrDefault(emptyList())
    /** 当前接口和模型是否还没被认定为「不支持工具调用」。 */
    fun toolsSupported(): Boolean = !channelNoTools() && toolsKey() !in noToolsList()
    internal fun markToolsUnsupported() {
        val k = toolsKey()
        val l = noToolsList()
        if (k !in l) prefs.aiNoToolsJson = JSONArray(l + k).toString()
    }

    /** 等用户点「确定/取消」的确认卡片（按对话 id）。 */
    class PendingConfirm(val title: String, val detail: String, val confirmLabel: String, internal val result: CompletableDeferred<Boolean>) {
        fun answer(ok: Boolean) { result.complete(ok) }
    }
    val agentConfirms = androidx.compose.runtime.mutableStateMapOf<String, PendingConfirm>()
    /** 助手要求的页面跳转（MainActivity 收集后执行）。 */
    val agentNav = kotlinx.coroutines.flow.MutableSharedFlow<app.cuotiben.assist.AgentNav>(extraBufferCapacity = 8)
    /** 助手要恢复备份时请界面选一个文件（MainActivity 收集，选完把字节放进去；取消放 null）。 */
    val backupPicks = kotlinx.coroutines.flow.MutableSharedFlow<CompletableDeferred<ByteArray?>>(extraBufferCapacity = 2)
    /** 操作记录（聊天消息 id）→ 撤销。只在本次运行的内存里；过了时限或重启后就不能撤销了。 */
    val actionUndos = androidx.compose.runtime.mutableStateMapOf<Long, suspend () -> Unit>()

    private inner class RepoAgentHost(private val ctx: app.cuotiben.assist.AgentContext) : app.cuotiben.assist.AgentHost {
        override suspend fun confirm(title: String, detail: String, confirmLabel: String): Boolean {
            val key = ctx.chatId
            val p = PendingConfirm(title, detail, confirmLabel, CompletableDeferred())
            agentConfirms[key] = p
            return try { withTimeoutOrNull(CONFIRM_TIMEOUT_MS) { p.result.await() } ?: false } finally { if (agentConfirms[key] === p) agentConfirms.remove(key) }
        }
        override fun navigate(to: app.cuotiben.assist.AgentNav) { agentNav.tryEmit(to) }
        override suspend fun pickBackupFile(): ByteArray? {
            val d = CompletableDeferred<ByteArray?>()
            if (!backupPicks.tryEmit(d)) return null
            return withTimeoutOrNull(CONFIRM_TIMEOUT_MS) { d.await() }
        }
    }

    /** 在对话里记一行「已做了什么」；能撤销的登记撤销函数（[app.cuotiben.assist.ActionLine.undoTtlMs] 后过期）。 */
    internal suspend fun insertActionLine(chatId: String, a: app.cuotiben.assist.ActionLine): Long {
        val mid = dao.insertChat(ChatMsg(questionId = chatId, role = "assistant", content = a.text, at = System.currentTimeMillis(), kind = CHAT_ACTION))
        val u = a.undo
        if (u != null) {
            actionUndos[mid] = u
            a.undoTtlMs?.let { ttl -> scope.launch { delay(ttl); actionUndos.remove(mid) } }
        }
        return mid
    }

    /** 点了操作记录上的「撤销」。返回 false = 已经不能撤销。 */
    suspend fun undoAction(msgId: Long): Boolean = withContext(Dispatchers.IO) {
        val u = actionUndos.remove(msgId) ?: return@withContext false
        u()
        val m = dao.chatMsg(msgId)
        if (m != null && !m.content.endsWith(UNDONE_SUFFIX)) {
            dao.setChatContent(msgId, m.content + UNDONE_SUFFIX)
            if (FreeChat.isFree(m.questionId)) touchFree(m.questionId) else touch(m.questionId) { it }
        }
        true
    }

    /** 给助手的额外说明：今天的日期、科目、当前是哪道题 / 随手问。 */
    private fun agentInfo(q: Question, free: Boolean): String = buildString {
        append(AGENT_RULES)
        append("\n今天是 ${day(System.currentTimeMillis())}。学生的科目：${prefs.subjects.joinToString("、") { it.name }.ifEmpty { "（还没有）" }}。")
        if (free) append("\n这是一串「随手问」，还没记进错题本。学生说「存成错题」「记下来」之类时，调用 create_question（from_conversation=true），并根据对话填好题目、正确答案、错因、知识点和科目。")
        else append("\n当前对话所在的题是 No. ${q.serial}（${q.subject}；每科各自编号）。学生说「这道题」时就指它，调用工具时不填编号默认就是它；只写数字编号时默认指${q.subject}这一科。")
    }

    /** 改一道题（整行读-改-写在一个事务里）；进笔记本的内容变了就排队重传。返回改之前的那一行。 */
    internal suspend fun editQuestion(id: String, f: (Question) -> Question): Question? = withContext(Dispatchers.IO) {
        val old = db.withTransaction {
            val q = dao.get(id) ?: return@withTransaction null
            val n = numbered(q, f(q)).let { it.copy(aiAnswer = keepAiFlag(q, it)) }.copy(updatedAt = maxOf(System.currentTimeMillis(), q.updatedAt + 1), dirty = true)
            val requeue = prefs.notebookEnabled && notebookContentChanged(q, n)
            dao.upsert(n.copy(notebookPending = requeue || q.notebookPending, notebookSource = q.notebookSource))
            q
        } ?: return@withContext null
        requestSync()
        old
    }

    /** 撤销：把题目内容、归档、复习状态改回 [old] 的样子（同步与笔记本字段保留现在的）。 */
    internal suspend fun restoreQuestion(old: Question) {
        editQuestion(old.id) { cur ->
            cur.copy(subject = old.subject, subjectId = old.subjectId, text = old.text, wrongAnswer = old.wrongAnswer, correctAnswer = old.correctAnswer,
                note = old.note, tags = old.tags, knowledge = old.knowledge, errorCause = old.errorCause, archived = old.archived,
                correctStreak = old.correctStreak, similar = old.similar, deleted = old.deleted,
                serial = if (cur.subjectId != old.subjectId) old.serial else cur.serial, aiAnswer = old.aiAnswer).withCard(old.card)
        }
    }

    /** 助手记一次复习评分（和复习页同一套 FSRS）；返回撤销函数。 */
    internal suspend fun reviewWithUndo(id: String, r: Rating): (suspend () -> Unit)? = withContext(Dispatchers.IO) {
        val before = dao.get(id) ?: return@withContext null
        val known = dao.logsFor(id).map { it.id }.toSet()
        review(id, r)
        val added = dao.logsFor(id).filter { it.id !in known }.map { it.id }
        val undo: suspend () -> Unit = { added.forEach { dao.deleteLog(it) }; restoreQuestion(before) }
        undo
    }

    /** 撤销「随手问存成错题」：对话挪回随手问，照片放回去，删掉那道新题。 */
    internal suspend fun undoSaveFree(snapshot: FreeChat, qid: String) = withContext(Dispatchers.IO) {
        val q = dao.get(qid)
        var path: String? = null
        val img = q?.imageList?.firstOrNull { it.group == QImage.Q }
        if (img != null) {
            val b = images.bestLocalBytes(img.key)
            if (b != null) { val f = java.io.File(freeDir, "${snapshot.id}.jpg"); f.writeBytes(b); path = f.path }
        }
        dao.moveChat(qid, snapshot.id)
        val now = System.currentTimeMillis()
        editFree { list ->
            val revived = snapshot.copy(deleted = false, movedTo = null, image = path, imageDriveId = null, dirty = true, updatedAt = maxOf(now, (list.firstOrNull { it.id == snapshot.id }?.updatedAt ?: 0) + 1))
            if (list.any { it.id == snapshot.id }) list.map { if (it.id == snapshot.id) revived else it } else listOf(revived) + list
        }
        if (q != null) delete(qid)
        requestSync()
    }

    /** 删科目前的快照（撤销用）。 */
    internal class SubjectSnapshot(val subject: Subject, val index: Int, val questions: List<Question>, val examsJson: String,
        val examSubjects: List<String>, val nbMap: Any?, val nbMeta: Any?, val lastSubjectId: String)

    internal suspend fun snapshotSubject(id: String): SubjectSnapshot? = withContext(Dispatchers.IO) {
        val s = subjectById(id) ?: return@withContext null
        SubjectSnapshot(s, prefs.subjects.indexOfFirst { it.id == id }, dao.bySubject(id), prefs.examsJson, prefs.examSubjects,
            JSONObject(prefs.notebookMap).opt(id), JSONObject(prefs.notebookMeta).opt(id), prefs.lastSubjectId)
    }

    /** 撤销删科目：科目放回原位，题目挪回来，考试范围和笔记本映射还原。 */
    internal suspend fun undoDeleteSubject(sn: SubjectSnapshot) = withContext(Dispatchers.IO) {
        editSubjects { l ->
            if (l.any { it.id == sn.subject.id } || Subjects.findByName(l, sn.subject.name) != null) l to Unit
            else l.toMutableList().apply { add(sn.index.coerceIn(0, size), sn.subject) } to Unit
        }
        for (old in sn.questions) editQuestion(old.id) { cur -> cur.copy(subjectId = old.subjectId, subject = old.subject, serial = old.serial) }
        for (old in sn.questions) dao.setNotebookState(old.id, old.notebookPending, old.notebookSource)
        val oldExams = Exam.decode(sn.examsJson).associateBy { it.id }
        prefs.examsJson = Exam.encode(prefs.exams.map { e -> oldExams[e.id]?.let { e.copy(subjects = it.subjects) } ?: e })
        prefs.examSubjects = sn.examSubjects
        if (sn.nbMap != null) prefs.notebookMap = JSONObject(prefs.notebookMap).put(sn.subject.id, sn.nbMap).toString()
        if (sn.nbMeta != null) prefs.notebookMeta = JSONObject(prefs.notebookMeta).put(sn.subject.id, sn.nbMeta).toString()
        prefs.lastSubjectId = sn.lastSubjectId
        refreshWidget()
        requestSync()
    }

    /** 恢复备份前的快照：每道题（含已删的）+ 复习记录 + 对话，随手问元数据 + 消息。 */
    internal class BackupSnapshot(val questions: Map<String, Triple<Question, List<ReviewLog>, List<ChatMsg>>>, val free: Map<String, Pair<FreeChat, List<ChatMsg>>>)

    internal suspend fun snapshotAll(): BackupSnapshot = withContext(Dispatchers.IO) {
        val logs = dao.allLogs().groupBy { it.questionId }
        BackupSnapshot(dao.allIncludingDeleted().associate { q -> q.id to Triple(q, logs[q.id] ?: emptyList(), dao.chatFor(q.id)) },
            allFreeChats.associate { c -> c.id to (c to dao.chatFor(c.id)) })
    }

    /** 撤销恢复备份：被备份改过的题改回原样，备份新加的题删掉；随手问同理。返回改回的条数。 */
    internal suspend fun undoRestore(sn: BackupSnapshot): Int = withContext(Dispatchers.IO) {
        var n = 0
        val now = System.currentTimeMillis()
        for (q in dao.allIncludingDeleted()) {
            val old = sn.questions[q.id]
            if (old == null) { if (!q.deleted) { delete(q.id); n++ }; continue }
            if (q.updatedAt == old.first.updatedAt) continue
            dao.replaceWithLogs(old.first.copy(updatedAt = maxOf(now, q.updatedAt + 1), dirty = true, driveFileId = q.driveFileId,
                notebookPending = q.notebookPending, notebookSource = q.notebookSource), old.second.map { it.copy(id = 0) })
            dao.replaceChat(q.id, old.third.map { it.copy(id = 0) })
            n++
        }
        for (c in allFreeChats) {
            val old = sn.free[c.id]
            if (old == null) { if (!c.deleted) { deleteFreeChat(c.id); n++ }; continue }
            if (c.updatedAt == old.first.updatedAt) continue
            dao.replaceChat(c.id, old.second.map { it.copy(id = 0) })
            editFree { list -> list.map { if (it.id == c.id) old.first.copy(updatedAt = maxOf(now, c.updatedAt + 1), dirty = true, driveFileId = c.driveFileId, image = c.image ?: old.first.image) else it } }
            n++
        }
        requestSync()
        n
    }

    // ——————————————— 「助手」栏：随手问 ———————————————

    /** 全部随手问元数据，含墓碑（删掉/存成错题、等着同步出去的）。 */
    internal val allFreeChats: List<FreeChat> get() = FreeChat.decode(prefs.freeChatsJson)
    val freeChats: List<FreeChat> get() = allFreeChats.filter { !it.deleted }
    fun freeChat(id: String): FreeChat? = freeChats.firstOrNull { it.id == id }

    private val freeLock = Any()
    /** 改随手问元数据（读-改-写一起做，免得同步和聊天同时写丢一方）。 */
    private fun editFree(f: (List<FreeChat>) -> List<FreeChat>) = synchronized(freeLock) {
        prefs.freeChatsJson = FreeChat.encode(f(FreeChat.decode(prefs.freeChatsJson)))
    }

    /** 这串随手问有新消息：记下修改时间，等同步。 */
    internal fun touchFree(id: String) {
        val now = System.currentTimeMillis()
        editFree { list -> list.map { if (it.id == id && !it.deleted) it.copy(updatedAt = maxOf(now, it.updatedAt + 1), dirty = true) else it } }
        requestSync()
    }

    /** 删掉/存成错题：留墓碑（同步出去后别的手机也删），本机消息与照片删掉。 */
    private fun tombstoneFree(id: String, movedTo: String?) {
        val now = System.currentTimeMillis()
        editFree { list -> list.map { if (it.id == id) it.copy(deleted = true, movedTo = movedTo, text = "", image = null, dirty = true, updatedAt = maxOf(now, it.updatedAt + 1)) else it } }
        requestSync()
    }
    private val freeDir get() = java.io.File(ctx.filesDir, "free").apply { mkdirs() }

    /** 最近的对话（每串的最后一条消息）：随手问 + 题目详情里问过的。 */
    fun threads(limit: Int = 40): Flow<List<ChatMsg>> =
        kotlinx.coroutines.flow.combine(dao.observeThreads(limit), hiddenThreads) { l, h -> if (h.isEmpty()) l else l.filter { it.questionId !in h } }

    /** 刚删、还在撤销窗口里的随手问（列表里先藏起来）。 */
    private val hiddenThreads = kotlinx.coroutines.flow.MutableStateFlow(emptySet<String>())

    /** 0.5.0：删随手问不再弹确认框——先藏起来，[delayMs] 后才真删；返回撤销。 */
    fun deleteFreeChatWithUndo(id: String, delayMs: Long): () -> Unit {
        hiddenThreads.value = hiddenThreads.value + id
        val job = scope.launch {
            delay(delayMs)
            runCatching { deleteFreeChat(id) }
            pendingDeletes.remove("free:$id")
            hiddenThreads.value = hiddenThreads.value - id
        }
        pendingDeletes["free:$id"] = job
        return { if (pendingDeletes.remove("free:$id")?.also { it.cancel() } != null) hiddenThreads.value = hiddenThreads.value - id }
    }

    /** 0.5.0：清空题目对话不再弹确认框——清空后返回一个能恢复原对话的撤销。 */
    suspend fun clearChatWithUndo(id: String): suspend () -> Unit = withContext(Dispatchers.IO) {
        val old = dao.chatFor(id)
        clearChat(id)
        val undo: suspend () -> Unit = { withContext(Dispatchers.IO) { dao.replaceChat(id, old); touch(id) { it } } }
        undo
    }

    /** 新开一串随手问（还不发消息）。[image] 为裁好的题目照片，复制进应用私有目录。 */
    suspend fun createFreeChat(text: String, image: Uri?): String = withContext(Dispatchers.IO) {
        val id = FreeChat.PREFIX + UUID.randomUUID().toString().replace("-", "").take(16)
        val path = image?.let { u ->
            runCatching {
                val f = java.io.File(freeDir, "$id.jpg")
                ctx.contentResolver.openInputStream(u)!!.use { inp -> f.outputStream().use { inp.copyTo(it) } }
                f.path
            }.getOrNull()
        }
        val now = System.currentTimeMillis()
        editFree { listOf(FreeChat(id, text.trim(), path, now, updatedAt = now, dirty = true)) + it }
        requestSync()
        id
    }

    /** 开一串随手问并发出第一句（快捷芯片或打字）。 */
    suspend fun startFreeChat(text: String, image: Uri?, first: String, kind: String = ""): String {
        val id = createFreeChat(text, image)
        sendChat(id, first, kind)
        return id
    }

    /** 随手问在发给助手时当成一道「临时题目」：只有题目文字。 */
    private fun freeQuestion(id: String): Question? {
        val f = freeChat(id) ?: return null
        return Question(id = id, serial = 0, subject = "", text = f.text, createdAt = f.at, updatedAt = f.at, hasImage = f.hasImage)
    }

    private suspend fun freeImages(id: String): List<String> = withContext(Dispatchers.IO) {
        if (!prefs.aiVision) return@withContext emptyList()
        val path = ensureFreeImage(id) ?: return@withContext emptyList()
        listOfNotNull(runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1024) sample *= 2
            val bmp = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@runCatching null
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull())
    }

    /**
     * 「存成错题」：用随手问建一道新题（照片 → 题干图，题目文字，助手最后一次回答 → 笔记，回答里的「答案：…」→ 正确答案），
     * 科目交给 AI 自动归类（没开时记进「其他」），整串对话挪进这道题。
     */
    suspend fun saveFreeAsQuestion(id: String, fill: Draft? = null): Question = withContext(Dispatchers.IO) {
        val f = freeChat(id)
        val history = dao.chatFor(id)
        val firstUser = history.firstOrNull { it.role == "user" && it.kind.isEmpty() }?.content
        val reply = history.lastOrNull { it.role == "assistant" && it.kind != CHAT_GOTIT && it.kind != CHAT_ACTION }?.content
            ?: history.lastOrNull { it.role == "assistant" && it.kind != CHAT_ACTION }?.content ?: ""
        val text = f?.text?.takeIf { it.isNotBlank() } ?: firstUser ?: ""
        val img = ensureFreeImage(id)?.let { java.io.File(it) }?.takeIf { it.exists() }
        val keepLast = prefs.lastSubjectId
        // [fill]：助手根据对话填好的题目、答案、错因、知识点、科目（空的项按原来的规则取）
        val q = save(Draft(
            subject = fill?.subject.orEmpty(), text = fill?.text?.takeIf { it.isNotBlank() } ?: text,
            wrongAnswer = fill?.wrongAnswer.orEmpty(),
            correctAnswer = fill?.correctAnswer?.takeIf { it.isNotBlank() } ?: FreeChat.answerFrom(reply),
            note = fill?.note?.takeIf { it.isNotBlank() } ?: reply,
            tags = fill?.tags.orEmpty(), knowledge = fill?.knowledge.orEmpty(), errorCause = fill?.errorCause.orEmpty(),
            addImages = if (img != null) listOf(QImage.Q to Uri.fromFile(img)) else emptyList(),
        ), autoClassify = fill?.subject.isNullOrBlank())
        if (keepLast.isNotEmpty()) prefs.lastSubjectId = keepLast // 自动归类不该改掉下次录题的默认科目
        dao.moveChat(id, q.id)
        touch(q.id) { it } // 对话随题目同步
        tombstoneFree(id, q.id) // 别的手机上这串随手问也删掉（对话随题目过去）
        img?.delete()
        dao.get(q.id) ?: q
    }

    /** 删掉一串随手问（消息和照片）。 */
    suspend fun deleteFreeChat(id: String) = withContext(Dispatchers.IO) {
        val f = freeChat(id)
        dao.deleteChatFor(id)
        tombstoneFree(id, null)
        f?.image?.let { java.io.File(it).delete() }
        chatError.remove(id)
        Unit
    }

    /** 清空这道题的对话。 */
    suspend fun clearChat(id: String) = withContext(Dispatchers.IO) { dao.deleteChatFor(id); touch(id) { it } }

    suspend fun saveSimilar(id: String, text: String) = withContext(Dispatchers.IO) { touch(id) { it.copy(similar = text.trim()) } }
    suspend fun saveExplanation(id: String, text: String) = withContext(Dispatchers.IO) {
        touch(id) { it.copy(note = if (it.note.isBlank()) text.trim() else it.note + "\n\n" + text.trim()) }
    }

    /** 新题编辑中的图（看图模型才发）：取第一张新照片现场压缩；没有就用已保存的封面图。 */
    suspend fun draftImageB64(d: Draft): String? = withContext(Dispatchers.IO) {
        if (!prefs.aiVision) return@withContext null
        val uri = d.addImages.firstOrNull { it.first == QImage.Q }?.second ?: d.addImages.firstOrNull()?.second
        if (uri != null) return@withContext runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1024) sample *= 2
            val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                ?: return@runCatching null
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
        if (d.id == null) return@withContext null
        val q = dao.get(d.id) ?: return@withContext null
        val keep = d.keepImages
        val img = (if (keep == null) q.imageList else q.imageList.filter { o -> keep.any { it.key == o.key } }).let { l -> l.firstOrNull { it.group == QImage.Q } ?: l.firstOrNull() }
        img?.let { images.smallJpeg(it.key) }?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
    }

    /**
     * AI 归类：把题目（看图模型再附图）和用户的科目列表发过去，要 JSON {subject, knowledge_points[], new_subject_suggestion?}。
     * 总共最多 [AI_CLASSIFY_TIMEOUT_MS]；带图失败（模型不支持看图等）时退回纯文字再试一次。
     */
    suspend fun classify(text: String, imageB64: String?): AiSuggestion =
        analyze(text, listOfNotNull(imageB64?.let { QImage.Q to it }), readGroups = emptyList(), timeoutMs = AI_CLASSIFY_TIMEOUT_MS)

    /**
     * 一次请求：归科目 + 知识点；[readGroups] 不空时顺便把这些分组的图转成文字（texts）。
     * [images] = (分组, JPEG base64)，按顺序附上。带图失败（模型不支持看图等）时退回纯文字再试一次（只归类）。
     */
    private suspend fun analyze(text: String, images: List<Pair<String, String>>, readGroups: List<String>, timeoutMs: Long,
                                wantAnswer: Boolean = false, answerWithoutImages: Boolean = false): AiSuggestion = withContext(Dispatchers.IO) {
        val names = prefs.subjects.map { it.name }
        val system = analyzeSystem(readGroups, wantAnswer)
        val user = "学生的科目列表：" + JSONArray(names).toString() + "\n" + text.ifBlank { "题目：（见图片）" } +
            (if (images.size > 1 || readGroups.isNotEmpty()) "\n附图依次是：" + images.mapIndexed { i, (g, _) -> "图${i + 1}=${QImage.label(g)}" }.joinToString("，") else "")
        val start = System.currentTimeMillis()
        val out = try {
            ai().complete(system, user, images.map { it.second }, timeoutMs)
        } catch (e: Exception) {
            val left = timeoutMs - (System.currentTimeMillis() - start)
            val visionRejected = images.isNotEmpty() && e is HttpError && e.code in 400..499 && e.code != 401 && e.code != 403 && e.code != 429
            if (!visionRejected || left < 1500) throw e
            ai().complete(analyzeSystem(emptyList(), wantAnswer && answerWithoutImages), user, emptyList(), minOf(left, if (wantAnswer && answerWithoutImages) AI_READ_TIMEOUT_MS else AI_CLASSIFY_TIMEOUT_MS))
        }
        parseSuggestion(out, names)
    }

    private fun draftText(subjectHint: String?, text: String, wrong: String, correct: String) = buildString {
        append("题目：${text.ifBlank { "（见图片）" }}\n")
        if (wrong.isNotBlank()) append("学生的错误答案：$wrong\n")
        if (correct.isNotBlank()) append("正确答案：$correct\n")
        if (!subjectHint.isNullOrBlank()) append("（当前暂选科目：$subjectHint，仅供参考）\n")
    }

    /** 添加页「AI 归类」按钮。 */
    suspend fun classifyDraft(d: Draft): AiSuggestion = classify(draftText(null, d.text, d.wrongAnswer, d.correctAnswer), draftImageB64(d))

    /**
     * 保存后后台归类（新题、用户没自己挑科目时）：AI 选了已有的另一门就改过去，并留一个小签（详情页可撤销）；
     * 建议新科目时留「新建科目 X」。知识点为空时顺手填上。失败/超时什么都不改。
     */
    suspend fun classifyAfterSave(id: String) = aiAfterSave(id, wantSubject = true, wantTexts = false)

    /** 能不能让 AI 给参考答案：答案栏空着，有题目文字或图；有图时渠道得能看图。 */
    fun canAiAnswer(q: Question): Boolean = prefs.aiConfigured && q.correctAnswer.isBlank() &&
        (if (q.imageList.isEmpty()) q.text.isNotBlank() else prefs.aiVision)

    /** 保存后自动要参考答案：开关开着（默认开）且 [canAiAnswer]。 */
    fun wantsAiAnswer(q: Question): Boolean = prefs.aiAutoAnswer && canAiAnswer(q)

    /** 每个分组第一张图（题干→我的解法→标准解答），给 AI 读图。 */
    private suspend fun groupImages(q: Question): List<Pair<String, String>> = QImage.groups.mapNotNull { g ->
        val img = q.imageList.firstOrNull { it.group == g } ?: return@mapNotNull null
        ensureThumb(img)
        val b = images.readJpeg(img.key) ?: images.smallJpeg(img.key) ?: return@mapNotNull null
        g to Base64.encodeToString(b, Base64.NO_WRAP)
    }

    /**
     * 保存后的后台 AI（一次请求）：[wantSubject] 归科目（新题、用户没自己挑时），[wantTexts] 把图转成文字填进空着的栏。
     * 只补空栏，不覆盖用户已填的内容；失败/超时什么都不改，也不提示。
     */
    suspend fun aiAfterSave(id: String, wantSubject: Boolean, wantTexts: Boolean, wantAnswer: Boolean = false) = withContext(Dispatchers.IO) {
        val q = dao.get(id) ?: return@withContext
        val read = if (wantTexts) textGroups(q) else emptyList()
        val answer = wantAnswer && canAiAnswer(q)
        val imgs = if (prefs.aiVision) (if (read.isNotEmpty()) groupImages(q) else listOfNotNull(imgB64(q)?.let { QImage.Q to it })) else emptyList()
        val sug = runCatching {
            analyze(draftText(null, q.text, q.wrongAnswer, q.correctAnswer), imgs, if (imgs.isEmpty()) emptyList() else read,
                if ((read.isNotEmpty() && imgs.isNotEmpty()) || answer) AI_READ_TIMEOUT_MS else AI_CLASSIFY_TIMEOUT_MS,
                wantAnswer = answer, answerWithoutImages = q.text.isNotBlank())
        }.onFailure { android.util.Log.w("Repo", "ai after save failed: ${it.javaClass.simpleName}") }.getOrNull() ?: return@withContext
        sug.texts?.takeIf { read.isNotEmpty() && !it.isEmpty }?.let { t -> touchIfChanged(id) { fillBlanks(it, t) } }
        // 读图没读出标准答案（或没有答案图）时才用参考答案；用户这期间填了答案就不动
        if (answer) sug.answer?.let { a -> touchIfChanged(id) { withAiAnswer(it, a) } }
        if (!wantSubject) {
            if (prefs.aiAutoTag && sug.knowledge.isNotEmpty()) touchIfChanged(id) { if (it.knowledge.isBlank()) it.copy(knowledge = joinList(sug.knowledge)) else it }
            return@withContext
        }
        val cur = dao.get(id) ?: return@withContext
        val target = sug.subject?.let { subjectByName(it) }
        var fromId: String? = null
        if (target != null && target.id != cur.subjectId) {
            fromId = cur.subjectId
            setQuestionSubject(id, target)
        }
        if (sug.knowledge.isNotEmpty() && cur.knowledge.isBlank()) touch(id) { it.copy(knowledge = joinList(sug.knowledge)) }
        if (target != null || sug.newSubject != null) aiNotes[id] = AiNote(sug, fromId)
        when {
            fromId != null -> notices.tryEmit("AI 把这道题归到了「${target!!.name}」（No. ${dao.get(id)?.serial ?: cur.serial}）")
            target == null && sug.newSubject != null -> notices.tryEmit("AI 建议新建科目「${sug.newSubject}」，可在题目详情里一键新建")
            else -> {}
        }
        Unit
    }

    /**
     * 详情页「让 AI 给答案」：答案栏空着时要一份参考答案填进去（标成 AI 参考答案）。
     * 返回 true = 填上了；false = 没给出 / 答案栏已经有内容；请求失败抛出（界面给一句提示）。
     */
    suspend fun aiAnswer(id: String): Boolean = withContext(Dispatchers.IO) {
        val q = dao.get(id) ?: return@withContext false
        if (!canAiAnswer(q)) return@withContext false
        val imgs = if (prefs.aiVision) groupImages(q).filter { it.first != QImage.MINE } else emptyList()
        val sug = analyze(draftText(null, q.text, q.wrongAnswer, q.correctAnswer), imgs, emptyList(), AI_READ_TIMEOUT_MS,
            wantAnswer = true, answerWithoutImages = q.text.isNotBlank())
        val a = sug.answer ?: return@withContext false
        var filled = false
        touchIfChanged(id) { cur -> withAiAnswer(cur, a).also { filled = it.aiAnswer && !cur.aiAnswer } }
        filled
    }

    /** 详情页「AI 识题」：把还空着的栏用图片补上。返回补上的栏数；失败抛出（界面给一句提示）。 */
    suspend fun readQuestion(id: String): Int = withContext(Dispatchers.IO) {
        val q = dao.get(id) ?: return@withContext 0
        val read = textGroups(q)
        if (read.isEmpty() || !prefs.aiVision) return@withContext 0
        val imgs = groupImages(q)
        if (imgs.isEmpty()) return@withContext 0
        val answer = prefs.aiAutoAnswer && q.correctAnswer.isBlank()
        val sug = analyze(draftText(null, q.text, q.wrongAnswer, q.correctAnswer), imgs, read, AI_READ_TIMEOUT_MS, wantAnswer = answer)
        var n = 0
        sug.texts?.let { t -> touchIfChanged(id) { cur -> fillBlanks(cur, t).also { f -> n = filledCount(cur, f) } } }
        if (answer) sug.answer?.let { a -> touchIfChanged(id) { cur -> withAiAnswer(cur, a).also { f -> if (f.aiAnswer && !cur.aiAnswer) n++ } } }
        if (sug.knowledge.isNotEmpty()) touchIfChanged(id) { if (it.knowledge.isBlank()) it.copy(knowledge = joinList(sug.knowledge)) else it }
        n
    }

    /** 只有内容真变了才写回（不白白改 updatedAt / 触发同步）。 */
    private suspend fun touchIfChanged(id: String, f: (Question) -> Question) {
        val cur = dao.get(id) ?: return
        if (f(cur) != cur) touch(id, f)
    }

    /** 把一道题改到另一门科目。 */
    suspend fun setQuestionSubject(id: String, s: Subject) = withContext(Dispatchers.IO) {
        touch(id) { it.copy(subjectId = s.id, subject = s.name) }
        prefs.lastSubjectId = s.id
    }

    /** 自动识别知识点：只输出 JSON 数组。 */
    suspend fun autoTag(id: String): List<String> = withContext(Dispatchers.IO) {
        val q = dao.get(id) ?: return@withContext emptyList()
        val out = ai().complete(
            "你是大学课程助教。只输出一个 JSON 字符串数组，列出这道题考查的 1 到 4 个知识点，每个不超过 10 个汉字，使用教材常用说法。不要输出任何其他文字。",
            questionText(q), imgB64(q),
        )
        val arr = runCatching { JSONArray(out.substring(out.indexOf('['), out.lastIndexOf(']') + 1)) }.getOrNull() ?: return@withContext emptyList()
        val kps = (0 until arr.length()).map { arr.optString(it).trim() }.filter { it.isNotEmpty() }.take(4)
        if (kps.isNotEmpty()) touch(id) { it.copy(knowledge = joinList(splitList(it.knowledge) + kps)) }
        kps
    }

    // ——————————————— 备份 ———————————————

    suspend fun backupJson(includeImages: Boolean): ByteArray = withContext(Dispatchers.IO) {
        val logs = dao.allLogs().groupBy { it.questionId }
        val store = if (includeImages) cloud() else null
        val arr = JSONArray()
        for (q in dao.all()) {
            val o = Codec.toJson(q, logs[q.id] ?: emptyList(), dao.chatFor(q.id))
            if (includeImages && q.imageList.isNotEmpty()) {
                val data = JSONObject()
                for (img in q.imageList) {
                    val b = images.bestLocalBytes(img.key) ?: img.driveId?.let { did -> store?.let { st -> runCatching { st.download(did) }.getOrNull() } }
                    if (b != null) data.put(img.key, Base64.encodeToString(b, Base64.NO_WRAP))
                }
                o.put("imageData", data)
            }
            arr.put(o)
        }
        // 随手问（0.3.2 起）：元数据 + 消息；带图时附照片字节
        val free = JSONArray()
        for (c in freeChats) {
            val o = FreeChat.toJson(c, dao.chatFor(c.id))
            if (includeImages) {
                val b = c.image?.let { java.io.File(it) }?.takeIf { it.exists() }?.readBytes()
                    ?: c.imageDriveId?.let { did -> store?.let { st -> runCatching { st.download(did) }.getOrNull() } }
                if (b != null) o.put("imageData", Base64.encodeToString(b, Base64.NO_WRAP))
            }
            free.put(o)
        }
        // 0.5.4：科目、考试、设置（含墓碑，不含密钥；导入时按同样的规则合并）
        val meta = MetaSync.toJson(prefs.metaDoc())
        JSONObject().put("app", "cuotiben").put("version", Codec.VERSION).put("exportedAt", System.currentTimeMillis())
            .put("subjects", meta.getJSONArray("subjects")).put("exams", meta.getJSONArray("exams")).put("settings", meta.getJSONArray("settings"))
            .put("questions", arr).put("freeChats", free).toString(1).toByteArray()
    }

    /** 导入：按 updatedAt 后写为准合并。返回 (新增或更新, 跳过)。 */
    suspend fun importJson(bytes: ByteArray): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val root = JSONObject(String(bytes))
        require(root.optString("app") == "cuotiben") { "不是错题本的备份文件" }
        val arr = root.getJSONArray("questions")
        var n = 0; var skip = 0
        // 0.5.4：先合并科目和考试（旧备份没有这两项就跳过）
        val remap = if (root.has("subjects") || root.has("exams") || root.has("settings")) mergeMeta(MetaSync.fromJson(root)).also { prefs.metaDirty = true } else emptyMap()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val existing = dao.get(o.getString("id"))
            val dec = Codec.decode(o, existing)
            val q = dec.q
            if (existing != null && existing.updatedAt >= q.updatedAt) { skip++; continue }
            var imported = q.copy(dirty = true, driveFileId = existing?.driveFileId)
            val legacy = o.optString("image")
            val data = o.optJSONObject("imageData")
            if (legacy.isNotEmpty() && images.importBytes(Base64.decode(legacy, Base64.NO_WRAP), q.id, keepPending = true)) {
                // 0.1.x 备份：单图，文件名主体 = 题目 id
                imported = withImages(imported, listOf(QImage(q.id, QImage.Q, existing?.imageDriveId, false)))
            } else if (data != null) {
                // 有图片字节的标记为待上传（云端 driveId 可能属于别的账号）
                imported = withImages(imported, q.imageList.map { img ->
                    val b64 = data.optString(img.key)
                    if (b64.isNotEmpty() && images.importBytes(Base64.decode(b64, Base64.NO_WRAP), img.key, keepPending = true)) img.copy(uploaded = false) else img
                })
            }
            dao.replaceWithLogs(imported, dec.logs)
            dec.chat?.let { dao.replaceChat(q.id, it) }
            adoptSubject(imported)
            // 备份里的号在本机撞了（或没号）：排到这一科最后
            dao.get(q.id)?.let { cur -> val fixed = numberOnArrival(cur); if (fixed.serial != cur.serial) dao.setNo(cur.id, fixed.serial) }
            n++
        }
        migrateMerged(remap)
        val free = root.optJSONArray("freeChats") ?: JSONArray()
        for (i in 0 until free.length()) {
            val o = free.getJSONObject(i)
            val (r, msgs) = runCatching { FreeChat.fromJson(o) }.getOrNull() ?: continue
            if (!FreeChat.isFree(r.id)) continue
            val local = allFreeChats.firstOrNull { it.id == r.id }
            if (local != null && local.updatedAt >= r.updatedAt) { skip++; continue }
            val bytes = o.optString("imageData").takeIf { it.isNotEmpty() }?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
            // 有照片字节的按「待上传」处理（云端 id 可能属于别的账号）
            applyFree(r.copy(dirty = true, driveFileId = local?.driveFileId, imageDriveId = if (bytes != null) null else r.imageDriveId), msgs, bytes, drive = null)
            n++
        }
        requestSync()
        n to skip
    }

    companion object {
        /** AI 归类最多等这么久（毫秒）；超时就不归类，保存不受影响。 */
        const val AI_CLASSIFY_TIMEOUT_MS = 8000L
        /** 读图转文字（连同归类）最多等这么久；在后台，超时就安静放弃。 */
        const val AI_READ_TIMEOUT_MS = 60_000L

        private fun groupKey(g: String) = when (g) { QImage.MINE -> "my_answer"; QImage.ANS -> "answer"; else -> "question" }

        /** 归类（+ 读图）的系统提示。[readGroups] 为要转成文字的图片分组。 */
        fun analyzeSystem(readGroups: List<String>, wantAnswer: Boolean = false): String {
            val base = "你是大学课程助教，负责把错题归到学生自己的科目里。只输出一个 JSON 对象，不要任何其他文字，格式：" +
                "{\"subject\": \"从给定科目列表中原样选一个最合适的；都不合适就填 null\", " +
                "\"knowledge_points\": [\"1 到 4 个考查的知识点，每个不超过 12 个字\"], " +
                "\"new_subject_suggestion\": \"只有列表里没有合适科目时才填一个简短的新科目名（如 复变函数），否则省略\"" +
                (if (wantAnswer) ", \"reference_answer\": \"这道题的参考答案\"" else "")
            val answerRule = if (!wantAnswer) "" else "\nreference_answer 的要求：学生没有标准答案，请你认真解这道题（学生的错误答案只作参考，不要照抄）。" +
                "先写最终答案，再用 2 到 6 步写出关键步骤，简明扼要；数学式一律用 LaTeX（行内 \$...\$，独立公式 \$\$...\$\$），JSON 里的反斜杠要写成 \\\\，换行写成 \\n；" +
                "题目看不清、缺条件或没有把握时填 null。"
            if (readGroups.isEmpty()) return "$base}$answerRule"
            val keys = readGroups.joinToString(", ") { g -> "\"${groupKey(g)}\": \"${QImage.label(g)}图里的全部文字\"" }
            return "$base, \"texts\": {$keys}}\n" +
                "texts 的要求：只按对应分组的图片逐字转写（题干图→question，我的解法图→my_answer，标准解答图→answer），不要解题、不要补充、不要改正；" +
                "保留原有分行和小题编号；数学式一律用 LaTeX（行内 \$...\$，独立公式 \$\$...\$\$）；看不清或没有该分组的图就填 null。" + answerRule
        }

        /** 答案栏空着才填 AI 参考答案并打上标记；用户已填的答案一个字都不动。 */
        fun withAiAnswer(q: Question, answer: String?): Question {
            val a = answer?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return q
            return if (q.correctAnswer.isNotBlank()) q else q.copy(correctAnswer = a, aiAnswer = true)
        }

        /**
         * 改完之后还算不算「AI 参考答案」：答案被改了（或清空）就去掉标记；调用方显式改了标记（撤销）以它为准。
         */
        fun keepAiFlag(old: Question, new: Question): Boolean =
            new.aiAnswer && new.correctAnswer.isNotBlank() && (new.correctAnswer == old.correctAnswer || new.aiAnswer != old.aiAnswer)

        /** 这道题有图、但对应文字栏还空着的分组（只有这些需要 AI 读）。 */
        fun textGroups(q: Question): List<String> = QImage.groups.filter { g ->
            q.imageList.any { it.group == g } && when (g) { QImage.MINE -> q.wrongAnswer.isBlank(); QImage.ANS -> q.correctAnswer.isBlank(); else -> q.text.isBlank() }
        }
        fun needsTexts(q: Question): Boolean = textGroups(q).isNotEmpty()

        /** 把 AI 读出的文字填进空栏：只填空着、且有对应分组图片的栏，用户已填的一个字都不动。 */
        fun fillBlanks(q: Question, t: AiTexts): Question {
            val groups = textGroups(q)
            fun pick(g: String, v: String?) = v?.trim()?.takeIf { g in groups && it.isNotEmpty() }
            return q.copy(
                text = pick(QImage.Q, t.question) ?: q.text,
                wrongAnswer = pick(QImage.MINE, t.mine) ?: q.wrongAnswer,
                correctAnswer = pick(QImage.ANS, t.answer) ?: q.correctAnswer,
            )
        }

        fun filledCount(before: Question, after: Question): Int =
            listOf(before.text to after.text, before.wrongAnswer to after.wrongAnswer, before.correctAnswer to after.correctAnswer).count { (a, b) -> a != b }

        private val LATEX_NT = setOf("neq", "nabla", "nu", "ne", "not", "ni", "nleq", "ngeq", "nmid", "times", "theta", "tan", "tanh", "text", "textbf", "textrm", "to", "tau", "top", "tfrac", "tilde", "triangle", "therefore", "tt")

        /**
         * 模型常把 LaTeX 的反斜杠直接写进 JSON 字符串（\frac 会被当成换页符、\alpha 直接报错）。
         * 没转义的「\ + 字母命令」补成 \\；\n、\t 开头的只在是常见 LaTeX 命令时才补（否则当作真的换行/制表）。
         */
        fun fixLatexEscapes(s: String): String = Regex("""(?<!\\)((?:\\\\)*)\\([a-zA-Z]+)""").replace(s) { m ->
            val pre = m.groupValues[1]; val word = m.groupValues[2]
            val keep = word.length < 2 && word[0] in "bfnrtu" || (word[0] == 'n' || word[0] == 't') && LATEX_NT.none { word.startsWith(it) } ||
                word[0] == 'u' && word.length >= 5 && word.substring(1, 5).all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
            if (keep) m.value else pre + "\\\\" + word
        }

        /** 解析 texts 对象；没有、或全是空/null 时返回 null。 */
        fun parseTexts(o: JSONObject): AiTexts? {
            val t = o.optJSONObject("texts") ?: return null
            fun s(vararg k: String): String? = k.firstNotNullOfOrNull { key ->
                if (!t.has(key) || t.isNull(key)) null else t.optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }
            }
            return AiTexts(s("question", "stem"), s("my_answer", "mine", "wrong_answer"), s("answer", "correct_answer")).takeIf { !it.isEmpty }
        }

        /** 解析 AI 归类 JSON；subject 必须在 [names] 里（宽松匹配），否则当作新科目建议。 */
        fun parseSuggestion(out: String, names: List<String>): AiSuggestion {
            val a = out.indexOf('{'); val b = out.lastIndexOf('}')
            require(a >= 0 && b > a) { "AI 没有返回 JSON" }
            val o = JSONObject(fixLatexEscapes(out.substring(a, b + 1)))
            fun str(k: String) = if (o.isNull(k)) null else o.optString(k).trim().takeIf { it.isNotEmpty() && it != "null" }
            val raw = str("subject")
            val match = raw?.let { r -> names.firstOrNull { it == Subjects.norm(r) } ?: names.firstOrNull { it.equals(r, true) }
                ?: names.firstOrNull { r.contains(it) || it.contains(r) } }
            val arr = o.optJSONArray("knowledge_points") ?: o.optJSONArray("knowledge") ?: JSONArray()
            val kps = (0 until arr.length()).map { arr.optString(it).trim() }.filter { it.isNotEmpty() && it != "null" }.take(4)
            var newSub = str("new_subject_suggestion")?.let { Subjects.norm(it).take(20) }
            if (match == null && newSub == null && raw != null) newSub = Subjects.norm(raw).take(20)
            if (newSub != null && names.any { it == newSub }) newSub = null
            val ans = str("reference_answer") ?: str("answer")?.takeIf { o.opt("answer") is String }
            return AiSuggestion(match, kps, newSub, parseTexts(o), ans)
        }

        const val CHAT_EXPLAIN = "explain"; const val CHAT_SIMILAR = "similar"; const val CHAT_REPHRASE = "rephrase"; const val CHAT_GOTIT = "gotit"
        const val CHAT_HINT = "hint"; const val CHAT_MISTAKE = "mistake"
        /** 助手执行的一次操作（聊天里显示成一行，可撤销）。 */
        const val CHAT_ACTION = "action"
        const val UNDONE_SUFFIX = " · 已撤销"
        /** 确认卡片 / 选备份文件最多等这么久，过了算取消。 */
        const val CONFIRM_TIMEOUT_MS = 10 * 60_000L

        /** 助手能操作 App 时附在系统提示后面的规则。 */
        const val AGENT_RULES = "\n\n【你还能操作错题本 App】你可以调用提供的工具：查错题、看统计和弱点、看今天要复习的、记新错题、改题、标已掌握、开始复习、出同类题考学生并记录熟练度、管理考试和科目、导出 PDF、传到笔记本、同步、恢复备份、打开页面。规则：\n" +
            "1. 查询类工具可以主动用来回答问题；会改动数据的工具，只在学生明确要求（或明确同意你的提议）时才用。\n" +
            "2. 题号每科各自从 1 编（不同科目可能都有 No. 3）：提到题目用「科目 No. 编号」，调用工具时也这样写（或用工具返回的 id）；不知道编号先查，绝不编造编号或题目内容。正确答案标着 AI 参考答案的，是 AI 生成、未经核对的，讲题时留意可能有错。\n" +
            "3. 删除、一次改 3 道以上、删科目、恢复备份时 App 会弹确认卡片，你照常调用即可；返回 cancelled 就说明学生取消了，没有做。\n" +
            "4. 做完后用一两句话说明结果。App 会在对话里显示带「撤销」的操作记录，不用重复细节。\n" +
            "5. 出同类题考学生：先调用 start_quiz 拿到原题，自己出一道考查同一方法的新题（不给答案），等学生作答后判断对错并讲评，再调用 record_review 记录熟练度（again 不会 / hard 模糊 / good 会了 / easy 很熟）。\n" +
            "6. 你接触不到登录、账号、API 密钥和接口设置；学生问起时请他自己到「我的」里设置。"

        /** 快捷芯片：显示的文字 → 实际发给助手的要求。 */
        fun chatInstruction(kind: String): String = when (kind) {
            CHAT_EXPLAIN -> "请按约定的讲法开始讲这道题：先一句思路提示，再分步讲，讲到关键一步停下来问我一个小问题。"
            CHAT_SIMILAR -> "举一反三：出 2 道考查同一方法、情境不同、难度相近的练习题。每题先写题目，最后统一给出「答案与提示」（每题一两句）。不要开场白。"
            CHAT_REPHRASE -> "换一种讲法：换个角度（图形直观、类比或更基础的推导）把关键步骤重新讲一遍，更短一些，讲完仍在关键处问我一个小问题。"
            CHAT_HINT -> "只给我下一步的提示，一两句话，不要给出答案和后面的步骤，让我自己先试。"
            CHAT_MISTAKE -> "对照我的错误答案和正确答案，指出我具体错在哪一步、为什么会这样错，最后给一句以后避免的提醒。没有我的错解时，说说这类题最常见的错法。"
            CHAT_GOTIT -> "我懂了。请用三到五行收尾：点明这道题的方法要点、我最可能的错因，以及下次遇到同类题的一句提醒。不要再提问。"
            else -> ""
        }

        /** 讲法（参考一对一讲题）：思路提示 → 分步 → 关键处停下提问 → 方法与错因；可无限追问。 */
        const val CHAT_SYSTEM = "你是一位耐心、严谨的大学课程讲题老师，正在和学生一对一讨论下面这道错题。规则：\n" +
            "1. 第一次讲题时：先用一两句给出思路提示（不要直接甩答案）；再分步讲解，每步一个短小标题；讲到最关键的一步时停下来，向学生提一个具体的小问题（以「想一想：」开头），等学生回答后再继续。\n" +
            "2. 学生回答后：先判断对不对并简短点评，再讲完剩下的步骤；最后点明这类题的方法，并结合学生的错误答案指出可能的错因。\n" +
            "3. 学生追问时，针对问题回答，简洁具体，不要重复整道题。\n" +
            "4. 用简体中文和 Markdown；数学式一律用 LaTeX：行内用 \$...\$，独立公式用 \$\$...\$\$。不要自称任何产品名。"

        /** 组装发给助手的消息：系统提示（含题目全文）+ 历史；图片附在第一条用户消息上。 */
        fun chatMessages(q: Question, history: List<ChatMsg>, imagesB64: List<String>, free: Boolean = false, agent: String? = null): JSONArray {
            val ctx = buildString {
                append("【题目信息】\n学科：${q.subject.ifBlank { "（未定，按题目判断）" }}\n")
                append("题目：${q.text.ifBlank { if (free && !q.hasImage) "（见学生的第一条消息）" else "（见图片）" }}\n")
                if (q.wrongAnswer.isNotBlank()) append("学生的错误答案：${q.wrongAnswer}\n")
                if (q.correctAnswer.isNotBlank()) append(if (q.aiAnswer) "参考答案（AI 生成，未经核对，可能有错）：" else "标准答案：").append("${q.correctAnswer}\n")
                if (q.note.isNotBlank()) append("学生笔记：${q.note}\n")
                if (q.causeList.isNotEmpty()) append("学生自己标的错因：${q.causeList.joinToString("、")}\n")
                if (q.knowledgeList.isNotEmpty()) append("知识点：${q.knowledgeList.joinToString("、")}\n")
                if (imagesB64.isNotEmpty() && free) append("附图：题目照片\n")
                else if (imagesB64.isNotEmpty()) {
                    val groups = q.imageList.sortedBy { QImage.groups.indexOf(it.group) }.take(imagesB64.size).map { QImage.label(it.group) }
                    append("附图依次为：${groups.joinToString("、")}\n")
                }
            }
            val arr = JSONArray().put(AiClient.msg("system", CHAT_SYSTEM + "\n\n" + ctx + (agent ?: "")))
            var first = true
            for (m in history) {
                if (m.role == "assistant") {
                    // 操作记录（不存原始的工具 JSON）：作为一句「已执行」告诉模型；连着的助手消息并成一条
                    val t = if (m.kind == CHAT_ACTION) "〔已执行操作：${m.content}〕" else m.content
                    val prev = if (arr.length() > 1) arr.optJSONObject(arr.length() - 1) else null
                    if (prev != null && prev.optString("role") == "assistant") prev.put("content", prev.optString("content") + "\n\n" + t)
                    else arr.put(AiClient.msg("assistant", t))
                    continue
                }
                val text = chatInstruction(m.kind).let { ins -> if (ins.isEmpty()) m.content else m.content + "\n（" + ins + "）" }
                arr.put(AiClient.msg("user", if (first) AiClient.userContent(text, imagesB64) else text))
                first = false
            }
            return arr
        }

        /** 每小时自动同步一次（需联网）。登录成功时排上，退出登录时取消。 */
        fun scheduleHourlySync(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(HOURLY_SYNC, ExistingPeriodicWorkPolicy.KEEP, req)
        }
        const val HOURLY_SYNC = "sync-hourly"

        fun cancelHourlySync(ctx: Context) { WorkManager.getInstance(ctx).cancelUniqueWork(HOURLY_SYNC) }

        /** 一本笔记本到这么多来源就换下一本（上限约 300） */
        const val NB_ROTATE_AT = 280

        /** 每天一次（约 21:30 后、有网时）把排队的题合并上传到笔记本。 */
        fun scheduleNotebook(ctx: Context) {
            val now = Calendar.getInstance()
            val at = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 21); set(Calendar.MINUTE, 30); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                if (before(now)) add(Calendar.DAY_OF_YEAR, 1)
            }
            val req = PeriodicWorkRequestBuilder<NotebookWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(at.timeInMillis - now.timeInMillis, TimeUnit.MILLISECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("notebook-daily", ExistingPeriodicWorkPolicy.KEEP, req)
        }

        /** 进笔记本 PDF 的内容（题目、答案、笔记、科目、图片及分组）是否不同；图片的上传状态不算。 */
        fun notebookContentChanged(a: Question, b: Question): Boolean =
            a.text != b.text || a.wrongAnswer != b.wrongAnswer || a.correctAnswer != b.correctAnswer || a.note != b.note ||
                a.subjectId != b.subjectId || a.subject != b.subject ||
                a.imageList.map { it.key to it.group }.toSet() != b.imageList.map { it.key to it.group }.toSet()

        fun day(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(t))
    }
}

class SyncWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val repo = (applicationContext as app.cuotiben.CuotiApp).repo
        val retry = repo.syncNow()
        runCatching { app.cuotiben.widget.CuotiWidget.refresh(applicationContext) }
        return if (retry && runAttemptCount < 6) Result.retry() else Result.success()
    }
}

/** 每日笔记本批量上传。 */
class NotebookWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val repo = (applicationContext as app.cuotiben.CuotiApp).repo
        if (!repo.prefs.notebookEnabled || !repo.prefs.notebookAuthorized) return Result.success()
        val retry = repo.flushNotebook(null)
        return if (retry && runAttemptCount < 4) Result.retry() else Result.success()
    }
}
