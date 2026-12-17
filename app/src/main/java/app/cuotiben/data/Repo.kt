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
import androidx.work.*
import app.cuotiben.fsrs.Fsrs
import app.cuotiben.fsrs.Rating
import app.cuotiben.sync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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
    val newImage: Uri? = null, val removeImage: Boolean = false,
    /** 科目 id；为空时按 [subject] 名字找，找不到就新建一门。 */
    val subjectId: String = "",
)

/** AI 归类结果。[subject] 一定是用户已有科目之一（或 null）；[newSubject] 是列表里没有时建议新建的名字。 */
data class AiSuggestion(val subject: String?, val knowledge: List<String>, val newSubject: String?)

/** 保存后后台归类留下的提示（题目详情里显示成小签）。[fromId] = 被 AI 改动前的科目 id（没改动为 null）。 */
data class AiNote(val sug: AiSuggestion, val fromId: String?)

class Repo(private val ctx: Context) {
    val db = Room.databaseBuilder(ctx, Db::class.java, "cuotiben.db").addMigrations(Db.MIGRATION_1_2).build()
    val dao = db.dao()
    val prefs = Prefs(ctx)
    val images = ImageStore(ctx)
    val fsrs = Fsrs()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncLock = Mutex()

    val questions: Flow<List<Question>> = dao.observe()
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
        if (name != null) prefs.examSubjects = prefs.examSubjects.filter { it != name }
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
        var hasImage = old?.hasImage ?: false
        var uploaded = old?.imageUploaded ?: false
        if (d.removeImage) { hasImage = false; uploaded = false; images.deleteAll(id) }
        if (d.newImage != null && images.import(d.newImage, id)) { hasImage = true; uploaded = false }
        val subj = d.subjectId.takeIf { it.isNotEmpty() }?.let { subjectById(it) } ?: ensureSubject(d.subject.ifBlank { "其他" })
        prefs.lastSubjectId = subj.id
        if (!prefs.subjectsSetupDone) prefs.subjectsSetupDone = true
        val base = old ?: Question(id = id, serial = dao.maxSerial() + 1, subject = subj.name, subjectId = subj.id, createdAt = now, updatedAt = now, due = now)
        val q = base.copy(
            subject = subj.name, subjectId = subj.id, text = d.text.trim(), wrongAnswer = d.wrongAnswer.trim(),
            correctAnswer = d.correctAnswer.trim(), note = d.note.trim(),
            tags = joinList(splitList(d.tags)), knowledge = joinList(splitList(d.knowledge)),
            hasImage = hasImage, imageUploaded = uploaded,
            imageDriveId = if (d.removeImage) null else base.imageDriveId,
            updatedAt = now, dirty = true,
            notebookPending = prefs.notebookEnabled || base.notebookPending,
        )
        // 删除图片时把 Drive 上的旧图一并删掉（后台）
        if (d.removeImage && base.imageDriveId != null) scope.launch { runCatching { driveToken()?.let { Drive(it).delete(base.imageDriveId) } } }
        dao.upsert(q)
        requestSync()
        if (autoClassify && prefs.aiConfigured && prefs.aiAutoSubject) scope.launch { runCatching { classifyAfterSave(q.id) } }
        else if (prefs.aiConfigured && prefs.aiAutoTag && q.knowledge.isBlank()) scope.launch { runCatching { autoTag(q.id) } }
        q
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        val q = dao.get(id) ?: return@withContext
        dao.upsert(q.copy(deleted = true, updatedAt = System.currentTimeMillis(), dirty = true, notebookPending = false))
        requestSync()
    }

    private suspend fun touch(id: String, f: (Question) -> Question) {
        val q = dao.get(id) ?: return
        dao.upsert(f(q).copy(updatedAt = System.currentTimeMillis(), dirty = true))
        requestSync()
    }

    suspend fun review(id: String, r: Rating) = withContext(Dispatchers.IO) {
        val q = dao.get(id) ?: return@withContext
        val now = System.currentTimeMillis()
        val s = fsrs.review(q.card, r, now)
        dao.insertLog(ReviewLog(questionId = id, rating = r.g, at = now, elapsedDays = s.elapsedDays, intervalMs = s.intervalMs))
        dao.upsert(q.withCard(s.card).copy(updatedAt = now, dirty = true))
        requestSync()
    }

    suspend fun loadThumb(q: Question): ImageBitmap? = withContext(Dispatchers.IO) {
        if (!q.hasImage) return@withContext null
        val f = images.thumb(q.id) ?: run {
            val did = q.imageDriveId ?: return@withContext null
            val t = driveToken() ?: return@withContext null
            runCatching { images.saveThumbFromRemote(q.id, Drive(t).download(did)) }
            images.thumb(q.id)
        } ?: return@withContext null
        runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull()
    }

    // ——————————————— 同步 ———————————————

    fun requestSync() { runCatching { enqueueSync() }.onFailure { android.util.Log.w("Repo", "requestSync failed", it) } }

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
            try { syncDrive(Drive(token)) } catch (e: HttpError) {
                if (e.code != 401) throw e
                GoogleAuth.invalidate(ctx, token)
                token = driveToken() ?: throw NeedSignIn()
                syncDrive(Drive(token))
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

    private suspend fun syncDrive(drive: Drive) {
        val remote = drive.list()
        val byName = remote.associateBy { it.name }
        val local = dao.allIncludingDeleted().associateBy { it.id }
        for (f in remote) {
            if (!f.name.startsWith("q_") || !f.name.endsWith(".json")) continue
            val id = f.name.removePrefix("q_").removeSuffix(".json")
            val l = local[id]
            if (l == null || f.updatedAt > l.updatedAt) {
                val (q, logs) = Codec.fromJson(JSONObject(String(drive.download(f.id))), l)
                dao.replaceWithLogs(q.copy(driveFileId = f.id, dirty = false), logs)
                adoptSubject(q)
                if (q.deleted) images.deleteAll(id)
                else if (l != null && l.hasImage && q.imageDriveId != l.imageDriveId) images.thumbFile(id).delete()
            } else if (l.driveFileId == null) dao.upsert(l.copy(driveFileId = f.id))
        }
        for (q in dao.dirty()) {
            val rf = byName["q_${q.id}.json"]
            if (rf != null && rf.updatedAt > q.updatedAt) continue
            var cur = q
            if (q.deleted) {
                q.imageDriveId?.let { drive.delete(it) }
                images.deleteAll(q.id)
                cur = cur.copy(imageDriveId = null, imageUploaded = false)
            } else if (q.hasImage && !q.imageUploaded) {
                val pf = images.pendingFile(q.id)
                if (pf.exists()) {
                    val imgId = drive.put(q.imageDriveId ?: byName["img_${q.id}.jpg"]?.id, "img_${q.id}.jpg", "image/jpeg", pf.readBytes(), q.updatedAt)
                    cur = cur.copy(imageDriveId = imgId, imageUploaded = true)
                    if (!prefs.notebookEnabled || !cur.notebookPending) images.deletePending(q.id)
                }
            }
            val fid = drive.put(cur.driveFileId ?: rf?.id, "q_${q.id}.json", "application/json", Codec.toJson(cur, dao.logsFor(q.id)).toString().toByteArray(), cur.updatedAt)
            val now = dao.get(q.id) ?: continue
            dao.upsert(now.copy(dirty = now.updatedAt != q.updatedAt, driveFileId = fid, imageDriveId = cur.imageDriveId, imageUploaded = cur.imageUploaded))
        }
    }

    // ——————————————— 笔记本 ———————————————

    private val nbLock = Mutex()

    /** 第 n 本：「错题本 · 高等数学」「错题本 · 高等数学 (2)」…（[sid] 为科目 id，用当前名字命名） */
    private fun nbDisplay(sid: String, n: Int = 1) = "错题本 · ${subjectById(sid)?.name ?: sid}" + if (n > 1) " ($n)" else ""

    private fun meta(subject: String): JSONObject = JSONObject(prefs.notebookMeta).optJSONObject(subject) ?: JSONObject()
    private fun setMeta(subject: String, name: String, idx: Int, count: Int) {
        prefs.notebookMap = JSONObject(prefs.notebookMap).put(subject, name).toString()
        prefs.notebookMeta = JSONObject(prefs.notebookMeta).put(subject, JSONObject().put("idx", idx).put("count", count)).toString()
    }

    /** 当前科目（按 id）该用的笔记本：没有就找/建；满 [NB_ROTATE_AT] 个来源就新建下一本。 */
    private suspend fun ensureNotebook(api: NotebookApi, subject: String): String {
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

    /** [subject] = 科目 id。 */
    fun notebookUrl(subject: String): String? {
        val name = JSONObject(prefs.notebookMap).optString(subject).takeIf { it.isNotEmpty() } ?: return null
        return prefs.notebookUrlTemplate.replace("{id}", name.removePrefix("notebooks/"))
    }

    private fun notebookHome(): String =
        prefs.notebookUrlTemplate.substringBefore("/notebook/{id}").substringBefore("{id}").trimEnd('/').ifEmpty { "https://notebook.google.com" }

    fun markdown(q: Question): String = buildString {
        append("# 错题 No.${q.serial} · ${q.subject}\n\n")
        append("记录日期：${day(q.createdAt)}\n\n")
        if (q.text.isNotBlank()) append("## 题目\n${q.text}\n\n") else append("## 题目\n（见同名图片来源）\n\n")
        if (q.wrongAnswer.isNotBlank()) append("## 我的错解\n${q.wrongAnswer}\n\n")
        if (q.correctAnswer.isNotBlank()) append("## 正确答案\n${q.correctAnswer}\n\n")
        if (q.note.isNotBlank()) append("## 笔记\n${q.note}\n\n")
        if (q.knowledgeList.isNotEmpty()) append("知识点：${q.knowledgeList.joinToString("、")}\n\n")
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
        val tok = GoogleAuth.token(ctx, GoogleAuth.NOTEBOOK, prefs.account)
        if (tok == null) { prefs.notebookError = "笔记本需要重新授权（在「我的」里点一下授权）"; return@withLock false }
        val api = NotebookApi(tok, prefs.gcpProject)
        try {
            val subjects = (listOfNotNull(subject) + pending.map { it.subjectId }).distinct()
            val driveTok = if (pending.any { it.hasImage && images.bestLocalBytes(it.id) == null }) runCatching { driveToken() }.getOrNull() else null
            for (s in subjects) {
                var nb = ensureNotebook(api, s)
                val qs = pending.filter { it.subjectId == s }.sortedBy { it.serial }
                if (qs.isEmpty()) continue
                val imgs = qs.filter { it.hasImage }.associate { q ->
                    q.id to (images.bestLocalBytes(q.id) ?: q.imageDriveId?.let { did -> driveTok?.let { t -> runCatching { Drive(t).download(did) }.getOrNull() } })
                }
                val revised = qs.filter { it.notebookSource != null }.map { it.id }.toSet()
                val title = "${subjectById(s)?.name ?: qs.first().subject} 错题 ${day(System.currentTimeMillis())} (${qs.size}题)" + if (revised.isNotEmpty()) " · ${revised.size}题修订" else ""
                val pdf = java.io.ByteArrayOutputStream().also {
                    app.cuotiben.export.PdfExporter.write(it, qs, true, images, title, onePerPage = true, revisedIds = revised, imageOf = { q -> imgs[q.id] })
                }.toByteArray()
                val src = try { api.addFile(nb, title, pdf, "application/pdf") } catch (e: HttpError) {
                    // 笔记本来源满了：标满、换下一本再传一次
                    if (e.code == 429 || e.code >= 500 || !e.body.contains("limit", ignoreCase = true)) throw e
                    val m = meta(s); setMeta(s, nb, m.optInt("idx", 1), NB_ROTATE_AT)
                    nb = ensureNotebook(api, s)
                    api.addFile(nb, title, pdf, "application/pdf")
                }
                bumpCount(s)
                for (q in qs) {
                    if (q.imageUploaded) images.pendingFile(q.id).delete()
                    val latest = dao.get(q.id) ?: continue
                    // 上传途中又被编辑过：留在队列，下一批作为修订
                    val editedMeanwhile = latest.text != q.text || latest.wrongAnswer != q.wrongAnswer || latest.correctAnswer != q.correctAnswer ||
                        latest.note != q.note || latest.imageDriveId != q.imageDriveId || latest.hasImage != q.hasImage
                    dao.upsert(latest.copy(notebookPending = editedMeanwhile || latest.subjectId != q.subjectId, notebookSource = src.ifEmpty { "ok" }))
                }
            }
            prefs.notebookError = ""
            false
        } catch (e: HttpError) {
            if (e.code == 404) { prefs.notebookMap = "{}"; prefs.notebookMeta = "{}" } // 笔记本被删了：下次重建
            prefs.notebookError = "笔记本：" + e.friendly()
            e.code == 429 || e.code >= 500
        } catch (e: java.io.IOException) {
            prefs.notebookError = "笔记本：网络不可用，稍后自动重试"; true
        }
      }
    }

    class Ask(val prompt: String, val url: String, val message: String, val needAuth: Boolean = false)

    fun askPrompt(q: Question): String = buildString {
        append("请根据笔记本来源中的错题 No.${q.serial}（${q.subject}），帮我：\n")
        append("1. 指出我的错解错在哪里；2. 给出正确思路与关键步骤；3. 总结考查的知识点和易错点。\n\n")
        append(markdown(q))
    }

    /**
     * 「问助手」：记住这道题（供分享回来时挂接）；把这道题（及该学科排队的题）立刻传进学科笔记本——
     * 没有笔记本就先建——然后返回该笔记本的网页地址。
     */
    suspend fun askAssistant(q: Question): Ask = withContext(Dispatchers.IO) {
        prefs.lastAskId = q.id
        val prompt = askPrompt(q)
        if (!prefs.notebookAuthorized) return@withContext Ask(prompt, notebookHome(), "提示词已复制；先授权笔记本，授权后再点一次「问助手」", needAuth = true)
        val cur = dao.get(q.id) ?: q
        if (cur.notebookSource == null && !cur.notebookPending) dao.upsert(cur.copy(notebookPending = true))
        val sid = q.subjectId.ifEmpty { ensureSubject(q.subject).id }
        flushNotebook(sid)
        val url = notebookUrl(sid)
        when {
            url == null -> Ask(prompt, notebookHome(), "提示词已复制；笔记本没建成（${prefs.notebookError.ifEmpty { "未知原因" }}），先打开首页")
            prefs.notebookError.isNotEmpty() -> Ask(prompt, url, "提示词已复制；这道题还没传上去：${prefs.notebookError}")
            else -> Ask(prompt, url, "提示词已复制，粘贴到对话框即可")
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
    private fun imgB64(q: Question): String? = if (!prefs.aiVision || !q.hasImage) null
        else images.thumb(q.id)?.readBytes()?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

    private fun questionText(q: Question) = buildString {
        append("学科：${q.subject}\n")
        append("题目：${q.text.ifBlank { "（见图片）" }}\n")
        if (q.wrongAnswer.isNotBlank()) append("学生的错误答案：${q.wrongAnswer}\n")
        if (q.correctAnswer.isNotBlank()) append("正确答案：${q.correctAnswer}\n")
        if (q.note.isNotBlank()) append("学生笔记：${q.note}\n")
    }

    fun explain(q: Question): Flow<String> = ai().stream(
        "你是一位耐心、严谨的大学课程助教。用简体中文讲解，先一句话点出错因，再分步给出正确解法，最后列出要记住的要点。数学式子用纯文本书写，避免 LaTeX。",
        questionText(q), imgB64(q),
    )

    fun similar(q: Question): Flow<String> = ai().stream(
        "你是大学课程的出题助教。根据学生的这道错题，出 3 道考查相同知识点、难度相近但情境不同的「举一反三」练习题。用简体中文和纯文本，格式：\n1. 题目……\n答案：……\n解析：……（一两句）\n题与题之间空一行，不要别的开场白。",
        questionText(q), imgB64(q),
    )

    /** 题图（看图模型才发）：已保存题目用缩略图；编辑中的新照片现场压缩。 */
    suspend fun draftImageB64(d: Draft): String? = withContext(Dispatchers.IO) {
        if (!prefs.aiVision) return@withContext null
        val uri = d.newImage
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
        if (d.removeImage || d.id == null) return@withContext null
        val q = dao.get(d.id) ?: return@withContext null
        imgB64(q)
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

    suspend fun saveSimilar(id: String, text: String) = withContext(Dispatchers.IO) { touch(id) { it.copy(similar = text.trim()) } }
    suspend fun saveExplanation(id: String, text: String) = withContext(Dispatchers.IO) {
        touch(id) { it.copy(note = if (it.note.isBlank()) text.trim() else it.note + "\n\n" + text.trim()) }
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
            val o = Codec.toJson(q, logs[q.id] ?: emptyList())
            if (includeImages && q.hasImage) {
                val b = images.bestLocalBytes(q.id) ?: q.imageDriveId?.let { did -> driveToken()?.let { runCatching { Drive(it).download(did) }.getOrNull() } }
                if (b != null) o.put("image", Base64.encodeToString(b, Base64.NO_WRAP))
            }
            arr.put(o)
        }
        JSONObject().put("app", "cuotiben").put("version", Codec.VERSION).put("exportedAt", System.currentTimeMillis())
            .put("questions", arr).toString(1).toByteArray()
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
            val (q, logs) = Codec.fromJson(o, existing)
            if (existing != null && existing.updatedAt >= q.updatedAt) { skip++; continue }
            var imported = q.copy(dirty = true, driveFileId = existing?.driveFileId)
            val img = o.optString("image")
            if (img.isNotEmpty() && images.importBytes(Base64.decode(img, Base64.NO_WRAP), q.id, keepPending = true)) {
                imported = imported.copy(hasImage = true, imageUploaded = false, imageDriveId = existing?.imageDriveId)
            }
            dao.replaceWithLogs(imported, logs)
            adoptSubject(imported)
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

        fun day(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(t))
    }
}

class SyncWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val repo = (applicationContext as app.cuotiben.CuotiApp).repo
        val retry = repo.syncNow()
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
