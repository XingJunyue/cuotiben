package app.cuotiben

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.AiChannel
import app.cuotiben.data.Backends
import app.cuotiben.data.SettingRec
import app.cuotiben.data.Codec
import app.cuotiben.data.Draft
import app.cuotiben.data.Exam
import app.cuotiben.data.ExamRec
import app.cuotiben.data.MetaDoc
import app.cuotiben.data.MetaSync
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import app.cuotiben.data.Subject
import app.cuotiben.data.SubjectRec
import app.cuotiben.data.Subjects
import app.cuotiben.sync.VersionedStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 0.5.4：科目、考试跨设备同步（合并规则、墓碑、同名合并挪题、首次上传、新装设备拉取、备份往返）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MetaSyncTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()

    private fun waitInit(repo: Repo) {
        val t0 = System.currentTimeMillis()
        while (!repo.subjectsInitDone && System.currentTimeMillis() - t0 < 10_000) Thread.sleep(20)
        assertTrue("科目初始化超时", repo.subjectsInitDone)
    }

    private fun metaIn(mem: CloudSyncTest.MemFolder): Pair<String, MetaDoc>? {
        val name = mem.names().singleOrNull { it.startsWith("meta_subjects_exams") } ?: return null
        return name to MetaSync.fromJson(JSONObject(String(mem.get(name))))
    }

    private fun putMeta(mem: CloudSyncTest.MemFolder, doc: MetaDoc, at: Long) {
        mem.putFile(VersionedStore.encode(MetaSync.FILE, at), MetaSync.encode(doc).toByteArray(), "application/json")
    }

    // ———————— 纯合并规则 ————————

    @Test fun mergeTakesNewerPerIdAndHonoursTombstones() {
        val local = MetaDoc(
            listOf(SubjectRec("a", "高等数学", 0, 10, 100), SubjectRec("b", "线性代数", 1, 10, 300), SubjectRec("c", "大学物理", 2, 10, 100)),
            listOf(ExamRec("e1", "期中", 1000, listOf("高等数学"), 1, 100), ExamRec("e2", "期末", 2000, listOf("线性代数"), 1, 500)),
        )
        val remote = MetaDoc(
            listOf(
                SubjectRec("a", "高数", 0, 10, 200),                // 云端改名更新 → 取云端
                SubjectRec("b", "线代", 1, 10, 200),                 // 本地更新 → 留本地
                SubjectRec("c", "大学物理", 2, 10, 150, 150),        // 云端删除更新 → 墓碑赢
                SubjectRec("d", "离散数学", 3, 20, 120),             // 本地没有 → 加进来
            ),
            listOf(ExamRec("e1", "期中", 1000, listOf("高等数学"), 1, 400, 400), ExamRec("e2", "期末(旧)", 2000, emptyList(), 1, 50), ExamRec("e3", "四级", 3000, listOf("大学英语"), 1, 60)),
        )
        val m = MetaSync.merge(local, remote, now = 9_999)
        val s = m.doc.subjects.associateBy { it.id }
        assertEquals("高数", s["a"]!!.name)
        assertEquals("线性代数", s["b"]!!.name)
        assertTrue(s["c"]!!.deleted)
        assertEquals("离散数学", s["d"]!!.name)
        assertEquals(listOf("高数", "线性代数", "离散数学"), MetaSync.liveSubjects(m.doc).map { it.name })
        val e = m.doc.exams.associateBy { it.id }
        assertTrue("较新的删除赢", e["e1"]!!.deleted)
        assertEquals("期末", e["e2"]!!.name)
        assertEquals(listOf("e2", "e3"), MetaSync.liveExams(m.doc).map { it.id })
        assertTrue(m.localChanged); assertTrue(m.remoteChanged); assertTrue(m.remap.isEmpty())

        // 删除后又在别处改了（更新）：活过来
        val back = MetaSync.merge(m.doc, MetaDoc(listOf(SubjectRec("c", "大学物理", 2, 10, 200)), emptyList()), 9_999)
        assertFalse(back.doc.subjects.first { it.id == "c" }.deleted)
        // 同样的东西再合并一次：两边都不变
        val again = MetaSync.merge(m.doc, m.doc, 10_000)
        assertFalse(again.localChanged); assertFalse(again.remoteChanged)
        // 一样新时结果和方向无关（两台设备算出来一样）
        val x = MetaDoc(listOf(SubjectRec("z", "甲", 0, 1, 5)), emptyList()); val y = MetaDoc(listOf(SubjectRec("z", "乙", 0, 1, 5)), emptyList())
        assertEquals(MetaSync.merge(x, y, 1).doc, MetaSync.merge(y, x, 1).doc)
    }

    @Test fun sameNameDifferentIdKeepsEarlierCreated() {
        val local = MetaDoc(listOf(SubjectRec("phone", "高等数学", 0, 5_000, 5_000)), emptyList())
        val remote = MetaDoc(listOf(SubjectRec("tablet", "高等数学", 0, 1_000, 1_000), SubjectRec("x", "思政", 1, 1_000, 1_000)), emptyList())
        val m = MetaSync.merge(local, remote, now = 9_000)
        assertEquals(mapOf("phone" to "tablet"), m.remap)
        assertEquals(listOf("tablet", "x"), MetaSync.liveSubjects(m.doc).map { it.id })
        val dropped = m.doc.subjects.first { it.id == "phone" }
        assertTrue("被并掉的留墓碑传上去", dropped.deleted && dropped.updatedAt >= 9_000)
        assertTrue(m.remoteChanged)
        // 0.5.4 以前就有的（创建时间 0）算最早
        val legacy = MetaSync.merge(MetaDoc(listOf(SubjectRec("old", "高等数学", 0, 0, 0)), emptyList()), remote, 9_000)
        assertEquals(mapOf("tablet" to "old"), legacy.remap)
    }

    @Test fun stampingMarksOnlyWhatChanged() {
        val subs = listOf(Subject("a", "高数"), Subject("b", "线代"))
        val legacy = MetaSync.withLegacy(MetaDoc(), subs, listOf(Exam("e", "期末", 100, listOf("高数"), 1)))
        assertTrue("老数据 updatedAt = 0", legacy.subjects.all { it.updatedAt == 0L } && legacy.exams.all { it.updatedAt == 0L })
        val renamed = MetaSync.stampSubjects(legacy, listOf(Subject("a", "高等数学"), Subject("b", "线代")), 50)
        assertEquals(50L, renamed.subjects.first { it.id == "a" }.updatedAt)
        assertEquals(0L, renamed.subjects.first { it.id == "b" }.updatedAt)
        val removed = MetaSync.stampSubjects(renamed, listOf(Subject("a", "高等数学")), 60)
        assertTrue(removed.subjects.first { it.id == "b" }.let { it.deleted && it.updatedAt == 60L })
        val exams = MetaSync.stampExams(removed, emptyList(), 70)
        assertTrue(exams.exams.single().deleted)
        assertEquals(exams, MetaSync.fromJson(MetaSync.toJson(exams)))
    }

    // ———————— 同步 ————————

    @Test fun firstSyncUploadsAllSubjectsAndExams() = runBlocking {
        val repo = app.repo
        waitInit(repo)
        repo.completeSubjectSetup(listOf("高等数学", "线性代数"))
        repo.addSubject("离散数学") // 没有题的科目也要同步
        repo.saveExam(Exam("e1", "高数期末", 1_000_000, listOf("高等数学"), 1))
        assertTrue(repo.prefs.metaDirty)
        val mem = CloudSyncTest.MemFolder()
        repo.syncWith(VersionedStore(mem))
        val (name, doc) = metaIn(mem)!!
        assertTrue(name.matches(Regex("meta_subjects_exams@\\d+\\.json")))
        assertEquals(listOf("高等数学", "线性代数", "离散数学"), MetaSync.liveSubjects(doc).map { it.name })
        assertEquals(listOf("高数期末"), MetaSync.liveExams(doc).map { it.name })
        assertFalse(repo.prefs.metaDirty)

        // 没改就不再上传；删一场考试 → 墓碑传上去，旧版本清掉
        repo.syncWith(VersionedStore(mem))
        assertEquals(name, metaIn(mem)!!.first)
        repo.deleteExam("e1")
        repo.syncWith(VersionedStore(mem))
        val after = metaIn(mem)!!
        assertTrue(after.first != name)
        assertTrue(after.second.exams.single().deleted)
        assertEquals(1, mem.names().count { it.startsWith("meta_") })
    }

    @Test fun freshDevicePullsSubjectsExamsAndAlignsQuestions() = runBlocking {
        val repo = app.repo
        waitInit(repo)
        assertTrue("全新安装、没开同步：照常弹课程勾选", repo.subjectsNeedSetup)
        // 平板上传过的：两门科目（离散数学没题）、一场考试、一道高数题
        val mem = CloudSyncTest.MemFolder()
        val t = System.currentTimeMillis() - 60_000
        putMeta(mem, MetaDoc(
            listOf(SubjectRec("s-gs", "高等数学", 0, t, t), SubjectRec("s-ls", "离散数学", 1, t, t)),
            listOf(ExamRec("ex", "期末", t + 86_400_000, listOf("离散数学"), t, t)),
        ), t)
        val q = Question(id = "tq1", serial = 1, subject = "高等数学", subjectId = "s-gs", text = "求极限", createdAt = t, updatedAt = t, due = t)
        mem.putFile(VersionedStore.encode("q_tq1.json", t), Codec.toJson(q, emptyList()).toString().toByteArray(), "application/json")

        repo.syncWith(VersionedStore(mem))
        assertEquals(listOf("s-gs" to "高等数学", "s-ls" to "离散数学"), repo.subjects.map { it.id to it.name })
        assertEquals(listOf("期末"), repo.exams.map { it.name })
        assertEquals("s-gs", repo.dao.get("tq1")!!.subjectId)
        assertFalse("拉到云端科目后不再弹课程勾选", repo.subjectsNeedSetup)
        assertTrue(repo.prefs.subjectsSetupDone)
    }

    @Test fun signedInFreshInstallWaitsForCloudBeforePicker() = runBlocking {
        val repo = app.repo
        waitInit(repo)
        assertTrue(repo.subjectsNeedSetup)
        repo.prefs.syncBackend = Backends.GDRIVE
        repo.prefs.signedIn = true
        assertFalse("已登录、第一次同步还没结束：先不弹", repo.subjectsNeedSetup)
        repo.prefs.lastSync = System.currentTimeMillis() // 同步完了、云端没有科目
        assertTrue(repo.subjectsNeedSetup)
        repo.prefs.signedIn = false
    }

    @Test fun pullingSameNameSubjectMergesAndMovesQuestions() = runBlocking {
        val repo = app.repo
        waitInit(repo)
        // 手机：重装后自己勾了「高等数学」、记了两道题
        repo.completeSubjectSetup(listOf("高等数学"))
        val mine = repo.subjectByName("高等数学")!!.id
        val a = repo.save(Draft(subjectId = mine, text = "手机题 1"))
        val b = repo.save(Draft(subjectId = mine, text = "手机题 2"))
        assertEquals(listOf(1, 2), listOf(a.serial, b.serial))
        repo.prefs.notebookMap = JSONObject().put(mine, "notebooks/nb-phone").toString()
        // 云端：平板上更早建的「高等数学」（另一个 id），已有一道 No. 1
        val mem = CloudSyncTest.MemFolder()
        val t = 1_000L
        putMeta(mem, MetaDoc(listOf(SubjectRec("s-tablet", "高等数学", 0, t, t)), emptyList()), t)
        val tq = Question(id = "tq", serial = 1, subject = "高等数学", subjectId = "s-tablet", text = "平板题", createdAt = t, updatedAt = t, due = t)
        mem.putFile(VersionedStore.encode("q_tq.json", t), Codec.toJson(tq, emptyList()).toString().toByteArray(), "application/json")

        repo.syncWith(VersionedStore(mem))
        assertEquals("只剩一门", listOf("s-tablet"), repo.subjects.map { it.id })
        val all = repo.dao.all()
        assertTrue("题目都挪到留下的那门", all.all { it.subjectId == "s-tablet" && it.subject == "高等数学" })
        assertEquals("科目内题号不重", listOf(1, 2, 3), all.map { it.serial }.sorted())
        assertEquals(1, repo.dao.get("tq")!!.serial)
        assertEquals("笔记本映射跟着走", "notebooks/nb-phone", JSONObject(repo.prefs.notebookMap).optString("s-tablet"))
        assertEquals("s-tablet", repo.prefs.lastSubjectId)
        // 挪过的题和带墓碑的设置文件都传上去了
        val doc = metaIn(mem)!!.second
        assertTrue(doc.subjects.first { it.id == mine }.deleted)
        for (id in listOf(a.id, b.id)) {
            val f = mem.names().single { it.startsWith("q_$id@") }
            assertEquals("s-tablet", JSONObject(String(mem.get(f))).getString("subjectId"))
        }
        assertTrue(repo.dao.dirty().isEmpty())
    }

    // ———————— 备份 ————————

    @Test fun backupRoundTripCarriesSubjectsAndExams() = runBlocking {
        val repo = app.repo
        waitInit(repo)
        repo.completeSubjectSetup(listOf("高等数学"))
        repo.addSubject("离散数学")
        repo.save(Draft(subject = "高等数学", text = "求导"))
        repo.saveExam(Exam("e1", "期末", 2_000_000, listOf("离散数学"), 1))
        val bytes = repo.backupJson(includeImages = false)
        val root = JSONObject(String(bytes))
        assertEquals(2, root.getJSONArray("subjects").length())
        assertEquals(1, root.getJSONArray("exams").length())

        // 本机之后删了考试（更新）：导入旧备份不把它弄回来
        repo.deleteExam("e1")
        repo.importJson(bytes)
        assertTrue(repo.exams.isEmpty())

        // 换一台全新设备导入：科目（含没题的）和考试都回来，题目对上科目
        val sp = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { repo.db.clearAllTables() }
        val fresh = Repo(app)
        waitInit(fresh)
        assertTrue(fresh.subjects.isEmpty())
        val older = JSONObject(String(bytes))
        fresh.importJson(older.toString().toByteArray())
        assertEquals(listOf("高等数学", "离散数学"), fresh.subjects.map { it.name })
        assertEquals(listOf("期末"), fresh.exams.map { it.name })
        val q = fresh.dao.all().single()
        assertEquals(fresh.subjectByName("高等数学")!!.id, q.subjectId)
        assertEquals(1, q.serial)
        assertFalse(fresh.subjectsNeedSetup)
        assertTrue("导入的要同步上去", fresh.prefs.metaDirty)

        // 备份里同名不同 id、且更早建的科目：并过来，题目挪过去
        val gs = fresh.subjectByName("高等数学")!!.id
        val doc = MetaDoc(listOf(SubjectRec("s-old", "高等数学", 0, 0, 1)), emptyList())
        val meta = MetaSync.toJson(doc)
        val other = JSONObject().put("app", "cuotiben").put("version", Codec.VERSION)
            .put("subjects", meta.getJSONArray("subjects")).put("exams", meta.getJSONArray("exams")).put("questions", org.json.JSONArray())
        fresh.importJson(other.toString().toByteArray())
        assertNull(fresh.subjectById(gs))
        assertNotNull(fresh.subjectById("s-old"))
        assertEquals("s-old", fresh.dao.all().single().subjectId)
        assertEquals(Subjects.norm("高等数学"), fresh.dao.all().single().subject)
    }

    // ———————— 设置（「全部同步」）————————

    @Test fun settingsMergeAndStamping() {
        val defaults = mapOf("archiveAfter" to "3", "aiAutoAnswer" to "true")
        // 从没改过（= 默认）的不建记录，免得新装设备的默认值盖掉别的设备
        val d0 = MetaSync.stampSettings(MetaDoc(), mapOf("archiveAfter" to "3", "aiAutoAnswer" to "true"), defaults, 10)
        assertTrue(d0.settings.isEmpty())
        val d1 = MetaSync.stampSettings(d0, mapOf("archiveAfter" to "5", "aiAutoAnswer" to "true", "ch:a" to "{}"), defaults, 20)
        assertEquals(setOf("archiveAfter", "ch:a"), d1.settings.map { it.key }.toSet())
        // 动态项没了 → 墓碑；固定项改回默认也要记（是一次真实修改）
        val d2 = MetaSync.stampSettings(d1, mapOf("archiveAfter" to "3", "aiAutoAnswer" to "true"), defaults, 30)
        assertTrue(d2.settings.first { it.key == "ch:a" }.deleted)
        assertEquals(SettingRec("archiveAfter", "3", 30), d2.settings.first { it.key == "archiveAfter" })
        // 合并：每项取较新的
        val remote = MetaDoc(settings = listOf(SettingRec("archiveAfter", "7", 25), SettingRec("ch:a", "{\"x\":1}", 40), SettingRec("aiAutoAnswer", "false", 5)))
        val m = MetaSync.merge(d2, remote, 50)
        val by = m.doc.settings.associateBy { it.key }
        assertEquals("3", by["archiveAfter"]!!.value)
        assertFalse("较新的修改让删掉的渠道回来", by["ch:a"]!!.deleted)
        assertEquals("false", by["aiAutoAnswer"]!!.value)
        assertEquals(m.doc, MetaSync.fromJson(MetaSync.toJson(m.doc)))
    }

    private fun wipeDevice() {
        for (n in listOf("settings", "secure", "secure_plain")) app.getSharedPreferences(n, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun preferencesChannelsAndNotebookMapSyncWithoutKeys() = runBlocking {
        val repo = app.repo
        waitInit(repo)
        repo.completeSubjectSetup(listOf("高等数学"))
        val sid = repo.subjectByName("高等数学")!!.id
        val p = repo.prefs
        p.archiveAfter = 5
        p.aiAutoAnswer = false
        p.aiAutoRead = false
        p.reminderMinuteOfDay = 21L * 60 + 15
        p.upsertChannel(AiChannel("ch-x", "DeepSeek", "https://api.deepseek.com/v1", listOf("deepseek-chat", "deepseek-vl"), listOf("deepseek-chat"), vision = false, ok = true, latencyMs = 321))
        p.setChannelKey("ch-x", "sk-super-secret-123")
        p.aiDefaultMode = "fixed"; p.selectModel("ch-x", "deepseek-chat")
        p.notebookMap = JSONObject().put(sid, "notebooks/nb-1").toString()
        p.notebookMeta = JSONObject().put(sid, JSONObject().put("idx", 2).put("count", 17)).toString()
        p.davUser = "me@example.com"; p.setDavPass("dav-pass-xyz")
        val mem = CloudSyncTest.MemFolder()
        repo.syncWith(VersionedStore(mem))
        val (name, doc) = metaIn(mem)!!
        val raw = String(mem.get(name))
        assertFalse("密钥不进同步文件", raw.contains("sk-super-secret-123"))
        assertFalse("同步后端的账号密码不进同步文件", raw.contains("dav-pass-xyz") || raw.contains("me@example.com"))
        assertFalse("本机测试结果不同步", raw.contains("latencyMs"))
        val keys = doc.settings.map { it.key }.toSet()
        assertTrue(keys.containsAll(listOf("archiveAfter", "aiAutoAnswer", "aiAutoRead", "remindMin", "aiDefaultMode", "aiFixedModel", "ch:ch-x", "nb:$sid")))

        // 另一台全新设备：设置、渠道（没有密钥）、笔记本映射都过来
        wipeDevice()
        val other = Repo(app)
        waitInit(other)
        assertEquals(3, other.prefs.archiveAfter)
        other.syncWith(VersionedStore(mem))
        val q = other.prefs
        assertEquals(5, q.archiveAfter)
        assertFalse(q.aiAutoAnswer); assertFalse(q.aiAutoRead)
        assertEquals(21L * 60 + 15, q.reminderMinuteOfDay)
        val ch = q.channel("ch-x")!!
        assertEquals("DeepSeek", ch.name); assertEquals("https://api.deepseek.com/v1", ch.baseUrl)
        assertEquals(listOf("deepseek-chat"), ch.usableModels); assertEquals(false, ch.vision)
        assertEquals("", q.channelKey("ch-x"))
        assertTrue("缺密钥时提示「这台设备还没填密钥」", q.channelFromSync("ch-x"))
        assertEquals("fixed", q.aiDefaultMode); assertEquals("ch-x|deepseek-chat", q.aiSelectedRef)
        assertEquals("notebooks/nb-1", JSONObject(q.notebookMap).getString(sid))
        assertEquals(17, JSONObject(q.notebookMeta).getJSONObject(sid).getInt("count"))
        assertEquals("", q.davUser)
        // 这台设备上新改一项 → 传回去，原设备拉到
        q.aiAutoTag = false
        other.syncWith(VersionedStore(mem))
        assertTrue(metaIn(mem)!!.second.settings.any { it.key == "aiAutoTag" && it.value == "false" })
        // 删除渠道：墓碑同步
        q.deleteChannel("ch-x")
        other.syncWith(VersionedStore(mem))
        assertTrue(metaIn(mem)!!.second.settings.first { it.key == "ch:ch-x" }.deleted)
    }

    @Test fun backupCarriesSettingsButNotKeys() = runBlocking {
        val repo = app.repo
        waitInit(repo)
        repo.prefs.archiveAfter = 0
        repo.prefs.upsertChannel(AiChannel("ch-b", "Kimi", "https://api.moonshot.cn/v1", listOf("kimi"), listOf("kimi")))
        repo.prefs.setChannelKey("ch-b", "sk-backup-secret")
        val bytes = repo.backupJson(includeImages = false)
        val txt = String(bytes)
        assertFalse(txt.contains("sk-backup-secret"))
        assertTrue(JSONObject(txt).getJSONArray("settings").length() >= 2)
        wipeDevice()
        val fresh = Repo(app)
        waitInit(fresh)
        fresh.importJson(bytes)
        assertEquals(0, fresh.prefs.archiveAfter)
        assertEquals("Kimi", fresh.prefs.channel("ch-b")!!.name)
        assertEquals("", fresh.prefs.channelKey("ch-b"))
    }
}
