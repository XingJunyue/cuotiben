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
data class AiSuggestion(val subject: String?, val knowledge: List<String>, val newSubject: String?)

/** 保存后后台归类留下的提示（题目详情里显示成小签）。[fromId] = 被 AI 改动前的科目 id（没改动为 null）。 */
data class AiNote(val sug: AiSuggestion, val fromId: String?)

class Repo(private val ctx: Context) {
    val db = Room.databaseBuilder(ctx, Db::class.java, "cuotiben.db").addMigrations(Db.MIGRATION_1_2, Db.MIGRATION_2_3).build()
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

    private val subjLock = Any()
    /** 科目列表（Compose 可观察）。 */
    val subjects: List<Subject> get() = prefs.subjects
    var subjectsInitDone by androidx.compose.runtime.mutableStateOf(false)
        private set
    /** 全新安装：初始化完、列表为空、还没勾过课程 → 显示一次性课程勾选。 */
    val subjectsNeedSetup: Boolean get() = subjectsInitDone && !prefs.subjectsSetupDone && prefs.subjects.isEmpty()
    /** 保存后 AI 归类留下的提示，按题目 id。 */
    val aiNotes = androidx.compose.runtime.mutableStateMapOf<String, AiNote>()
    /** 给界面的一次性轻提示（MainActivity 收集后弹出）。 */
    val notices = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)

    // 必须放在上面这些字段之后：协程可能立刻在 IO 线程上跑
    init { scope.launch { runCatching { initSubjects() }.onFailure { android.util.Log.w("Repo", "initSubjects failed", it) }; subjectsInitDone = true } }

    private fun <T> editSubjects(f: (List<Subject>) -> Pair<List<Subject>, T>): T = synchronized(subjLock) {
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
            ?.also { prefs.subjectsSetupDone = true }
    }

    /** 全新安装的一次性勾选。 */
    fun completeSubjectSetup(names: List<String>) {
        val picked = names.map { Subjects.norm(it) }.filter { it.isNotEmpty() }.distinct().ifEmpty { listOf("其他") }
        editSubjects { l -> picked.fold(l) { acc, n -> Subjects.add(acc, n).first } to Unit }
        prefs.subjectsSetupDone = true
        if (prefs.lastSubjectId.isEmpty()) prefs.lastSubjectId = prefs.subjects.firstOrNull()?.id ?: ""
    }

    fun moveSubject(id: String, delta: Int) { editSubjects { Subjects.move(it, id, delta) to Unit } }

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
                dao.upsert(q.copy(subject = n, subjectId = id, updatedAt = now, dirty = true))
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
            for (q in qs) {
                // 已在旧科目笔记本里的题，换科目后作为新题进新科目的笔记本
                val mirrored = q.notebookPending || q.notebookSource != null
                dao.upsert(q.copy(subjectId = target.id, subject = target.name, updatedAt = now, dirty = true,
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
            dao.upsert(cur.copy(subjectId = s.id, subject = s.name, dirty = cur.dirty || s.id != q.subjectId))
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
        val base = old ?: Question(id = id, serial = dao.maxSerial() + 1, subject = subj.name, subjectId = subj.id, createdAt = now, updatedAt = now, due = now)
        val q = base.copy(
            subject = subj.name, subjectId = subj.id, text = d.text.trim(), wrongAnswer = d.wrongAnswer.trim(),
            correctAnswer = d.correctAnswer.trim(), note = d.note.trim(),
            tags = joinList(splitList(d.tags)), knowledge = joinList(splitList(d.knowledge)),
            errorCause = joinList(splitList(d.errorCause).filter { it in ErrorCause.all }),
            images = QImage.encode(allImgs), hasImage = allImgs.isNotEmpty(),
            imageDriveId = cover?.driveId, imageUploaded = allImgs.all { it.uploaded },
            updatedAt = now, dirty = true,
        )
        // 只有进笔记本 PDF 的内容变了才重新排队（没改内容的保存不算一次修订）；从没进过笔记本的题照旧排队
        val requeue = prefs.notebookEnabled && (old == null || old.notebookSource == null || notebookContentChanged(old, q))
        // 删掉的图片：Drive 上的旧图一并删掉（后台）
        val gone = removed.mapNotNull { it.driveId }
        if (gone.isNotEmpty()) scope.launch { runCatching { driveToken()?.let { t -> gone.forEach { Drive(t).delete(it) } } } }
        writeKeepingNotebook(q, requeue)
        requestSync()
        if (autoClassify && prefs.aiConfigured && prefs.aiAutoSubject) scope.launch { runCatching { classifyAfterSave(q.id) } }
        else if (prefs.aiConfigured && prefs.aiAutoTag && q.knowledge.isBlank()) scope.launch { runCatching { autoTag(q.id) } }
        dao.get(q.id) ?: q
    }

    /**
     * 整行写回，但笔记本两个字段取库里最新的值（上传笔记本的协程可能刚改过它们）；[requeue] 时排队。
     * 读和写在同一个事务里，笔记本那边的定点更新插不进来。
     */
    private suspend fun writeKeepingNotebook(q: Question, requeue: Boolean = false) = db.withTransaction {
        val fresh = dao.get(q.id)
        dao.upsert(q.copy(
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
            dao.upsert(f(q).copy(updatedAt = System.currentTimeMillis(), dirty = true, notebookPending = q.notebookPending, notebookSource = q.notebookSource))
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
        if (archive) notices.tryEmit("No. ${q.serial} 连续答对 $streak 次，已归档")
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
        val t = driveToken() ?: return null
        runCatching { images.saveThumbFromRemote(img.key, Drive(t).download(did)) }
        images.thumb(img.key)
    }

    /** 一道题所有图片的字节（按 题干→我的解法→标准解答），本地没有的从 Drive 取；给 PDF / 笔记本。 */
    suspend fun imageBytes(q: Question, driveTok: String? = null): List<Pair<String, ByteArray>> = withContext(Dispatchers.IO) {
        val tok = driveTok ?: if (q.imageList.any { images.bestLocalBytes(it.key) == null }) runCatching { driveToken() }.getOrNull() else null
        q.imageList.sortedBy { QImage.groups.indexOf(it.group) }.mapNotNull { img ->
            val b = images.bestLocalBytes(img.key) ?: img.driveId?.let { did -> tok?.let { t -> runCatching { Drive(t).download(did) }.getOrNull() } }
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
        val l = prefs.exams
        prefs.examsJson = Exam.encode(if (l.any { it.id == e.id }) l.map { if (it.id == e.id) e else it } else l + e)
        refreshWidget()
    }

    fun deleteExam(id: String) { prefs.examsJson = Exam.encode(prefs.exams.filter { it.id != id }); refreshWidget() }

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

    /** 返回 true 表示需要稍后重试（网络、限流）。 */
    suspend fun syncNow(): Boolean {
      if (!prefs.signedIn) return false
      return syncLock.withLock {
        prefs.syncing = true
        try {
            var token = driveToken() ?: throw NeedSignIn()
            try { syncDrive(driveApi(token)) } catch (e: HttpError) {
                if (e.code != 401) throw e
                GoogleAuth.invalidate(ctx, token)
                token = driveToken() ?: throw NeedSignIn()
                syncDrive(driveApi(token))
            }
            prefs.lastSync = System.currentTimeMillis()
            prefs.syncError = ""
            false // 笔记本改为每日批量（NotebookWorker）与问助手时即时上传
        } catch (e: NeedSignIn) {
            prefs.syncError = "需要重新登录 Google 账号"; false
        } catch (e: HttpError) {
            prefs.syncError = e.friendly(); e.code == 429 || e.code >= 500
        } catch (e: java.io.IOException) {
            prefs.syncError = "网络不可用，稍后自动重试"; true
        } catch (e: Exception) {
            prefs.syncError = "同步出错：${e.javaClass.simpleName}"; false
        } finally { prefs.syncing = false }
      }
    }

    /** Drive 接口（测试里换成假的）。 */
    internal var driveApi: (String) -> DriveApi = { Drive(it) }

    /** 测试用：不经登录，直接拿 [api] 同步一次。 */
    internal suspend fun syncWith(api: DriveApi) = syncLock.withLock { syncDrive(api) }

    private suspend fun syncDrive(drive: DriveApi) {
        val remote = drive.list()
        val byName = remote.associateBy { it.name }
        val local = dao.allIncludingDeleted().associateBy { it.id }
        for (f in remote) {
            if (!f.name.startsWith("q_") || !f.name.endsWith(".json")) continue
            val id = f.name.removePrefix("q_").removeSuffix(".json")
            val l = local[id]
            if (l == null || f.updatedAt > l.updatedAt) {
                val dec = Codec.decode(JSONObject(String(drive.download(f.id))), l)
                val q = dec.q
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
            applyFree(r.copy(driveFileId = f.id, dirty = false), msgs, imageBytes = null, drive = drive)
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
        val tok = runCatching { driveToken() }.getOrNull() ?: return null
        val file = java.io.File(freeDir, "$id.jpg")
        return runCatching { file.writeBytes(driveApi(tok).download(did)); file.path }.getOrNull()?.also { p ->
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
        append("记录日期：${day(q.createdAt)}\n\n")
        if (q.text.isNotBlank()) append("## 题目\n${q.text}\n\n") else append("## 题目\n（见同名图片来源）\n\n")
        if (q.wrongAnswer.isNotBlank()) append("## 我的错解\n${q.wrongAnswer}\n\n")
        if (q.correctAnswer.isNotBlank()) append("## 正确答案\n${q.correctAnswer}\n\n")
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
            val driveTok = if (pending.any { q -> q.imageList.any { images.bestLocalBytes(it.key) == null } }) runCatching { driveToken() }.getOrNull() else null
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
        if (!sourceTitle.isNullOrBlank()) append("请看笔记本来源「$sourceTitle」里抬头印着「$head」的那一页（错题 No. ${q.serial}），帮我：\n")
        else append("请在笔记本来源里找抬头印着「$head」的那一页（错题 No. ${q.serial}），帮我：\n")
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
        if (q.correctAnswer.isNotBlank()) append("正确答案：${q.correctAnswer}\n")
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
                val sb = StringBuilder()
                try {
                    ai().streamChat(chatMessages(q, history, imgs, free)).collect { sb.append(it); chatLive[id] = sb.toString() }
                } catch (e: HttpError) {
                    // 模型不支持看图：去掉图片再试一次
                    val visionRejected = imgs.isNotEmpty() && sb.isEmpty() && e.code in 400..499 && e.code != 401 && e.code != 403 && e.code != 429
                    if (!visionRejected) throw e
                    ai().streamChat(chatMessages(q, history, emptyList(), free)).collect { sb.append(it); chatLive[id] = sb.toString() }
                }
                val reply = sb.toString().trim()
                if (reply.isEmpty()) throw java.io.IOException("助手没有返回内容")
                dao.insertChat(ChatMsg(questionId = id, role = "assistant", content = reply, at = System.currentTimeMillis(), kind = kind))
                if (free) touchFree(id)
                else if (kind == CHAT_SIMILAR) touch(id) { it.copy(similar = reply) } else touch(id) { it }
            } catch (e: Exception) {
                chatError[id] = when {
                    e is HttpError && e.code == 401 -> "接口拒绝了密钥（401），检查 API Key"
                    e is HttpError && e.code == 404 -> "接口地址或模型名不对（404）"
                    e is HttpError -> e.friendly()
                    e is java.io.IOException -> "连不上助手：" + (e.message ?: "网络不可用").take(60)
                    else -> "出错了：" + (e.message ?: e.javaClass.simpleName).take(60)
                }
            } finally { chatLive.remove(id) }
        }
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
    fun threads(limit: Int = 40): Flow<List<ChatMsg>> = dao.observeThreads(limit)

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
    suspend fun saveFreeAsQuestion(id: String): Question = withContext(Dispatchers.IO) {
        val f = freeChat(id)
        val history = dao.chatFor(id)
        val firstUser = history.firstOrNull { it.role == "user" && it.kind.isEmpty() }?.content
        val reply = history.lastOrNull { it.role == "assistant" && it.kind != CHAT_GOTIT }?.content
            ?: history.lastOrNull { it.role == "assistant" }?.content ?: ""
        val text = f?.text?.takeIf { it.isNotBlank() } ?: firstUser ?: ""
        val img = ensureFreeImage(id)?.let { java.io.File(it) }?.takeIf { it.exists() }
        val keepLast = prefs.lastSubjectId
        val q = save(Draft(
            subject = "", text = text, correctAnswer = FreeChat.answerFrom(reply), note = reply,
            addImages = if (img != null) listOf(QImage.Q to Uri.fromFile(img)) else emptyList(),
        ), autoClassify = true)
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
    suspend fun classify(text: String, imageB64: String?): AiSuggestion = withContext(Dispatchers.IO) {
        val names = prefs.subjects.map { it.name }
        val system = "你是大学课程助教，负责把错题归到学生自己的科目里。只输出一个 JSON 对象，不要任何其他文字，格式：" +
            "{\"subject\": \"从给定科目列表中原样选一个最合适的；都不合适就填 null\", " +
            "\"knowledge_points\": [\"1 到 4 个考查的知识点，每个不超过 12 个字\"], " +
            "\"new_subject_suggestion\": \"只有列表里没有合适科目时才填一个简短的新科目名（如 复变函数），否则省略\"}"
        val user = "学生的科目列表：" + JSONArray(names).toString() + "\n" + text.ifBlank { "题目：（见图片）" }
        val start = System.currentTimeMillis()
        val out = try {
            ai().complete(system, user, imageB64, AI_CLASSIFY_TIMEOUT_MS)
        } catch (e: Exception) {
            val left = AI_CLASSIFY_TIMEOUT_MS - (System.currentTimeMillis() - start)
            val visionRejected = imageB64 != null && e is HttpError && e.code in 400..499 && e.code != 401 && e.code != 403 && e.code != 429
            if (!visionRejected || left < 1500) throw e
            ai().complete(system, user, null, left)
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
    suspend fun classifyAfterSave(id: String) = withContext(Dispatchers.IO) {
        val q = dao.get(id) ?: return@withContext
        val sug = runCatching { classify(draftText(null, q.text, q.wrongAnswer, q.correctAnswer), imgB64(q)) }
            .onFailure { android.util.Log.w("Repo", "classify failed: ${it.javaClass.simpleName}") }.getOrNull() ?: return@withContext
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
            fromId != null -> notices.tryEmit("AI 把 No. ${cur.serial} 归到了「${target!!.name}」")
            target == null && sug.newSubject != null -> notices.tryEmit("AI 建议新建科目「${sug.newSubject}」，可在题目详情里一键新建")
            else -> {}
        }
        Unit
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
        val arr = JSONArray()
        for (q in dao.all()) {
            val o = Codec.toJson(q, logs[q.id] ?: emptyList(), dao.chatFor(q.id))
            if (includeImages && q.imageList.isNotEmpty()) {
                val data = JSONObject()
                for (img in q.imageList) {
                    val b = images.bestLocalBytes(img.key) ?: img.driveId?.let { did -> driveToken()?.let { runCatching { Drive(it).download(did) }.getOrNull() } }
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
                    ?: c.imageDriveId?.let { did -> driveToken()?.let { t -> runCatching { driveApi(t).download(did) }.getOrNull() } }
                if (b != null) o.put("imageData", Base64.encodeToString(b, Base64.NO_WRAP))
            }
            free.put(o)
        }
        JSONObject().put("app", "cuotiben").put("version", Codec.VERSION).put("exportedAt", System.currentTimeMillis())
            .put("questions", arr).put("freeChats", free).toString(1).toByteArray()
    }

    /** 导入：按 updatedAt 后写为准合并。返回 (新增或更新, 跳过)。 */
    suspend fun importJson(bytes: ByteArray): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val root = JSONObject(String(bytes))
        require(root.optString("app") == "cuotiben") { "不是错题本的备份文件" }
        val arr = root.getJSONArray("questions")
        var n = 0; var skip = 0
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
            n++
        }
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

        /** 解析 AI 归类 JSON；subject 必须在 [names] 里（宽松匹配），否则当作新科目建议。 */
        fun parseSuggestion(out: String, names: List<String>): AiSuggestion {
            val a = out.indexOf('{'); val b = out.lastIndexOf('}')
            require(a >= 0 && b > a) { "AI 没有返回 JSON" }
            val o = JSONObject(out.substring(a, b + 1))
            fun str(k: String) = if (o.isNull(k)) null else o.optString(k).trim().takeIf { it.isNotEmpty() && it != "null" }
            val raw = str("subject")
            val match = raw?.let { r -> names.firstOrNull { it == Subjects.norm(r) } ?: names.firstOrNull { it.equals(r, true) }
                ?: names.firstOrNull { r.contains(it) || it.contains(r) } }
            val arr = o.optJSONArray("knowledge_points") ?: o.optJSONArray("knowledge") ?: JSONArray()
            val kps = (0 until arr.length()).map { arr.optString(it).trim() }.filter { it.isNotEmpty() && it != "null" }.take(4)
            var newSub = str("new_subject_suggestion")?.let { Subjects.norm(it).take(20) }
            if (match == null && newSub == null && raw != null) newSub = Subjects.norm(raw).take(20)
            if (newSub != null && names.any { it == newSub }) newSub = null
            return AiSuggestion(match, kps, newSub)
        }

        const val CHAT_EXPLAIN = "explain"; const val CHAT_SIMILAR = "similar"; const val CHAT_REPHRASE = "rephrase"; const val CHAT_GOTIT = "gotit"
        const val CHAT_HINT = "hint"; const val CHAT_MISTAKE = "mistake"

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
        fun chatMessages(q: Question, history: List<ChatMsg>, imagesB64: List<String>, free: Boolean = false): JSONArray {
            val ctx = buildString {
                append("【题目信息】\n学科：${q.subject.ifBlank { "（未定，按题目判断）" }}\n")
                append("题目：${q.text.ifBlank { if (free && !q.hasImage) "（见学生的第一条消息）" else "（见图片）" }}\n")
                if (q.wrongAnswer.isNotBlank()) append("学生的错误答案：${q.wrongAnswer}\n")
                if (q.correctAnswer.isNotBlank()) append("标准答案：${q.correctAnswer}\n")
                if (q.note.isNotBlank()) append("学生笔记：${q.note}\n")
                if (q.causeList.isNotEmpty()) append("学生自己标的错因：${q.causeList.joinToString("、")}\n")
                if (q.knowledgeList.isNotEmpty()) append("知识点：${q.knowledgeList.joinToString("、")}\n")
                if (imagesB64.isNotEmpty() && free) append("附图：题目照片\n")
                else if (imagesB64.isNotEmpty()) {
                    val groups = q.imageList.sortedBy { QImage.groups.indexOf(it.group) }.take(imagesB64.size).map { QImage.label(it.group) }
                    append("附图依次为：${groups.joinToString("、")}\n")
                }
            }
            val arr = JSONArray().put(AiClient.msg("system", CHAT_SYSTEM + "\n\n" + ctx))
            var first = true
            for (m in history) {
                if (m.role == "assistant") { arr.put(AiClient.msg("assistant", m.content)); continue }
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
