package app.cuotiben

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.assist.AgentContext
import app.cuotiben.assist.AgentHost
import app.cuotiben.assist.AgentNav
import app.cuotiben.assist.AppTools
import app.cuotiben.assist.ToolOutcome
import app.cuotiben.data.ChatMsg
import app.cuotiben.data.Codec
import app.cuotiben.data.Draft
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import app.cuotiben.sync.NbApi
import app.cuotiben.sync.NbSource
import app.cuotiben.sync.ToolCall
import kotlinx.coroutines.flow.first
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
import java.util.UUID

/** 0.4.0 助手的每一类工具：查询、新建、修改、复习、考试、科目、导出/同步/恢复、跳转；确认卡片和撤销。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AgentToolsTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()

    class FakeHost(var answer: Boolean = true, var file: ByteArray? = null) : AgentHost {
        val confirms = mutableListOf<String>()
        val navs = mutableListOf<AgentNav>()
        override suspend fun confirm(title: String, detail: String, confirmLabel: String): Boolean { confirms += title; return answer }
        override fun navigate(to: AgentNav) { navs += to }
        override suspend fun pickBackupFile(): ByteArray? = file
    }

    private class FakeNb : NbApi {
        val uploads = mutableListOf<String>()
        val notebooks = LinkedHashMap<String, String>()
        override suspend fun listOwned() = notebooks.toMap()
        override suspend fun findByName(displayName: String) = notebooks[displayName]
        override suspend fun sourceCount(notebook: String) = uploads.size
        override suspend fun create(displayName: String) = "notebooks/nb-${notebooks.size + 1}".also { notebooks[displayName] = it }
        override suspend fun addFile(notebook: String, title: String, bytes: ByteArray, mime: String): String { uploads += title; return "$notebook/sources/s${uploads.size}" }
        override suspend fun getSource(name: String): NbSource? = NbSource(name, "t", NbSource.ACTIVE)
    }

    private suspend fun AppTools.tool(name: String, args: String = "{}"): Pair<JSONObject, ToolOutcome> {
        val o = execute(ToolCall("c", name, args))
        return JSONObject(o.result) to o
    }

    private fun tools(repo: Repo, host: FakeHost, current: Question? = null, chatId: String? = null) =
        AppTools(repo, host, AgentContext(chatId ?: current?.id ?: "free-test", current?.id))

    private suspend fun seed(repo: Repo): List<Question> {
        repo.completeSubjectSetup(listOf("高等数学", "线性代数", "大学物理"))
        return listOf(
            repo.save(Draft(subject = "高等数学", text = "求极限 lim sinx/x", knowledge = "重要极限", errorCause = "概念不清")),
            repo.save(Draft(subject = "高等数学", text = "求导 x^x", knowledge = "对数求导", errorCause = "计算失误")),
            repo.save(Draft(subject = "线性代数", text = "求特征值", knowledge = "特征值", errorCause = "方法不会")),
            repo.save(Draft(subject = "高等数学", text = "泰勒展开 eˣ", knowledge = "泰勒公式,重要极限", errorCause = "概念不清")),
            repo.save(Draft(subject = "大学物理", text = "动量守恒", knowledge = "动量", errorCause = "审题错误")),
        )
    }

    @Test fun queryTools() = runBlocking {
        val repo = app.repo
        val qs = seed(repo)
        val t = tools(repo, FakeHost())
        val (bySubject, _) = t.tool("search_questions", """{"subject":"高数"}""")
        assertEquals("宽松匹配科目名", 3, bySubject.getInt("total"))
        assertEquals(2, t.tool("search_questions", """{"knowledge":"重要极限"}""").first.getInt("total"))
        assertEquals(2, t.tool("search_questions", """{"error_cause":"概念不清"}""").first.getInt("total"))
        assertEquals(1, t.tool("search_questions", """{"query":"特征值"}""").first.getInt("total"))
        repo.setArchived(qs[0].id, true)
        assertEquals(1, t.tool("search_questions", """{"mastered":true}""").first.getInt("total"))
        assertEquals(4, t.tool("search_questions", """{"mastered":false}""").first.getInt("total"))
        assertEquals(0, t.tool("search_questions", """{"from":"2000-01-01","to":"2000-01-02"}""").first.getInt("total"))
        val one = t.tool("get_question", """{"no":"${qs[2].ref}"}""").first.getJSONObject("question")
        assertEquals("求特征值", one.getString("text"))
        val subjects = t.tool("list_subjects").first.getJSONArray("subjects")
        assertEquals("高等数学", subjects.getJSONObject(0).getString("name"))
        assertEquals(2, subjects.getJSONObject(0).getInt("learning"))
        val stats = t.tool("get_stats", """{"dimension":"error_cause"}""").first
        assertEquals(4, stats.getInt("learning"))
        assertTrue(stats.getJSONArray("weak_points").length() > 0)
        assertEquals("新题当天到期", 4, t.tool("get_review_due").first.getInt("due_now"))
        val (search, out) = t.tool("search_questions", """{"subject":"线性代数"}""")
        assertNull("查询不留操作记录", out.action)
        assertTrue(search.getBoolean("ok"))
        // 不暴露设置：没有任何工具能读写 AI 接口、密钥、登录
        val names = (0 until AppTools.SCHEMA.length()).map { AppTools.SCHEMA.getJSONObject(it).getJSONObject("function").getString("name") }
        assertFalse(names.any { it.contains("key") || it.contains("login") || it.contains("account") || it.contains("endpoint") || it.contains("ai_") })
        assertEquals("未知工具报错", false, t.tool("set_api_key", """{"key":"x"}""").first.getBoolean("ok"))
    }

    @Test fun createAndEditWithUndo() = runBlocking {
        val repo = app.repo
        val qs = seed(repo)
        val host = FakeHost()
        val t = tools(repo, host, current = qs[0])
        // 新建（题目对话里：独立的一道新题）
        val (c, co) = t.tool("create_question", """{"text":"同类题：lim tanx/x","correct_answer":"1","knowledge":["重要极限"],"error_causes":["粗心","乱写"],"subject":"高等数学"}""")
        val created = repo.dao.all().single { it.text == "同类题：lim tanx/x" }
        assertEquals(c.getInt("no"), created.serial)
        assertEquals("粗心", created.errorCause)
        assertTrue(co.action!!.text.startsWith("已记成新错题"))
        co.action!!.undo!!()
        assertTrue(repo.dao.get(created.id)!!.deleted)

        // 修改：不填编号 = 这道题
        val (u, uo) = t.tool("update_question", """{"correct_answer":"1","append_note":"等价无穷小","add_tags":["期中"],"subject":"线性代数"}""")
        assertTrue(u.getBoolean("ok"))
        val after = repo.dao.get(qs[0].id)!!
        assertEquals("1", after.correctAnswer); assertEquals("等价无穷小", after.note); assertEquals("期中", after.tags); assertEquals("线性代数", after.subject)
        assertTrue(uo.action!!.text.startsWith("已修改 ${qs[0].ref}"))
        assertEquals("换科目取新科目的下一个号", 2, repo.dao.get(qs[0].id)!!.serial)
        assertEquals(2, u.getInt("no"))
        uo.action!!.undo!!()
        val back = repo.dao.get(qs[0].id)!!
        assertEquals("", back.correctAnswer); assertEquals("", back.note); assertEquals("高等数学", back.subject)
        assertEquals("撤销放回原号", 1, back.serial)

        // 标为已掌握（1 道，不用确认）+ 撤销
        val (_, mo) = t.tool("set_mastered", """{"nos":[${qs[1].serial}],"mastered":true}""")
        assertTrue(repo.dao.get(qs[1].id)!!.archived)
        assertTrue(host.confirms.isEmpty())
        assertEquals("已标为已掌握 · ${qs[1].ref}", mo.action!!.text)
        mo.action!!.undo!!()
        assertFalse(repo.dao.get(qs[1].id)!!.archived)
    }

    @Test fun bulkAndDeleteNeedConfirmation() = runBlocking {
        val repo = app.repo
        val qs = seed(repo)
        val host = FakeHost(answer = false)
        val t = tools(repo, host)
        val four = qs.take(4).joinToString(",") { "\"${it.ref}\"" }
        // 3 道以内不确认
        t.tool("bulk_edit", """{"nos":["${qs[0].ref}","${qs[1].ref}","${qs[2].ref}"],"add_tags":["期末"]}""")
        assertTrue(host.confirms.isEmpty())
        // 超过 3 道：先确认；取消 = 什么都没改
        val (r, ro) = t.tool("set_mastered", """{"nos":[$four],"mastered":true}""")
        assertEquals(1, host.confirms.size)
        assertTrue(r.getBoolean("cancelled")); assertNull(ro.action)
        assertTrue(repo.dao.all().none { it.archived })
        host.answer = true
        val (_, bo) = t.tool("bulk_edit", """{"nos":[$four],"subject":"大学物理","remove_tags":["期末"]}""")
        assertEquals(2, host.confirms.size)
        assertTrue(qs.take(4).all { repo.dao.get(it.id)!!.subject == "大学物理" })
        bo.action!!.undo!!()
        assertEquals(listOf("高等数学", "高等数学", "线性代数", "高等数学"), qs.take(4).map { repo.dao.get(it.id)!!.subject })
        assertEquals("期末", repo.dao.get(qs[0].id)!!.tags)

        // 删除：哪怕 1 道也要确认；取消不删
        host.answer = false
        val (d0, _) = t.tool("delete_questions", """{"nos":["${qs[4].ref}"]}""")
        assertTrue(d0.getBoolean("cancelled"))
        assertTrue(repo.questions.first().any { it.id == qs[4].id })
        host.answer = true
        val (_, del) = t.tool("delete_questions", """{"nos":["${qs[4].ref}"]}""")
        assertEquals(4, host.confirms.size)
        assertFalse("删除后先藏起来", repo.questions.first().any { it.id == qs[4].id })
        assertEquals(AppTools.DELETE_UNDO_MS, del.action!!.undoTtlMs)
        del.action!!.undo!!()
        assertTrue("撤销后回来", repo.questions.first().any { it.id == qs[4].id })
        assertFalse(repo.dao.get(qs[4].id)!!.deleted)
    }

    @Test fun reviewTools() = runBlocking {
        val repo = app.repo
        val qs = seed(repo)
        val host = FakeHost()
        val t = tools(repo, host, current = qs[0])
        val (s, so) = t.tool("start_review", """{"subject":"高等数学"}""")
        assertEquals(3, s.getInt("count"))
        val nav = host.navs.single() as AgentNav.Review
        assertEquals(3, nav.ids.size)
        assertNull("开始复习只是跳转，没有撤销", so.action!!.undo)
        val weak = t.tool("start_review", """{"weak":true,"limit":2}""").first
        assertEquals(2, weak.getInt("count"))
        val quiz = t.tool("start_quiz").first
        assertEquals("求极限 lim sinx/x", quiz.getJSONObject("question").getString("text"))
        val before = repo.dao.get(qs[0].id)!!
        val (rr, ro) = t.tool("record_review", """{"rating":"good"}""")
        assertEquals("会了", rr.getString("rating"))
        assertEquals(1, repo.dao.logsFor(qs[0].id).size)
        assertTrue(repo.dao.get(qs[0].id)!!.due > before.due)
        ro.action!!.undo!!()
        assertEquals(0, repo.dao.logsFor(qs[0].id).size)
        assertEquals(before.due, repo.dao.get(qs[0].id)!!.due)
        assertEquals(before.reps, repo.dao.get(qs[0].id)!!.reps)
        assertFalse(t.tool("record_review", """{"rating":"perfect"}""").first.getBoolean("ok"))
    }

    @Test fun examAndSubjectTools() = runBlocking {
        val repo = app.repo
        val qs = seed(repo)
        val host = FakeHost()
        val t = tools(repo, host)
        val (e, eo) = t.tool("save_exam", """{"name":"高数期末","date":"2099-01-10","subjects":["高数"]}""")
        val exam = repo.exams.single()
        assertEquals(listOf("高等数学"), exam.subjects)
        assertTrue(e.getJSONObject("exam").getInt("days_left") > 0)
        t.tool("save_exam", """{"name":"高数期末","date":"2099-01-12"}""")
        assertEquals(1, repo.exams.size)
        assertEquals("2099-01-12", AppTools.day(repo.exams.single().date))
        assertEquals(1, t.tool("list_exams").first.getJSONArray("exams").length())
        host.answer = false
        assertTrue(t.tool("delete_exam", """{"name":"高数期末"}""").first.getBoolean("cancelled"))
        host.answer = true
        val (_, dx) = t.tool("delete_exam", """{"name":"高数期末"}""")
        assertTrue(repo.exams.isEmpty())
        dx.action!!.undo!!()
        assertEquals(1, repo.exams.size)
        eo.action!!.undo!!() // 撤销「新建」= 删掉
        assertTrue(repo.exams.isEmpty())

        // 科目：新建 / 改名 / 排序 / 删除（带确认，可撤销）
        val (_, ao) = t.tool("add_subject", """{"name":"复变函数"}""")
        assertNotNull(repo.subjectByName("复变函数"))
        assertFalse(t.tool("add_subject", """{"name":"复变函数"}""").first.getBoolean("ok"))
        ao.action!!.undo!!()
        assertNull(repo.subjectByName("复变函数"))
        val (_, rn) = t.tool("rename_subject", """{"name":"线性代数","new_name":"线代"}""")
        assertEquals("线代", repo.dao.get(qs[2].id)!!.subject)
        rn.action!!.undo!!()
        assertEquals("线性代数", repo.dao.get(qs[2].id)!!.subject)
        val (_, mv) = t.tool("move_subject", """{"name":"大学物理","position":1}""")
        assertEquals("大学物理", repo.subjects.first().name)
        mv.action!!.undo!!()
        assertEquals(listOf("高等数学", "线性代数", "大学物理"), repo.subjects.map { it.name }.take(3))
        val needTarget = t.tool("delete_subject", """{"name":"高等数学"}""").first
        assertFalse(needTarget.getBoolean("ok"))
        val before = host.confirms.size
        val (_, ds) = t.tool("delete_subject", """{"name":"高等数学","move_to":"大学物理"}""")
        assertEquals(before + 1, host.confirms.size)
        assertNull(repo.subjectByName("高等数学"))
        assertEquals("大学物理", repo.dao.get(qs[0].id)!!.subject)
        ds.action!!.undo!!()
        assertEquals("高等数学", repo.subjects.first().name)
        assertEquals("高等数学", repo.dao.get(qs[0].id)!!.subject)
        assertEquals("大学物理", repo.dao.get(qs[4].id)!!.subject)
    }

    @Test fun exportNotebookSyncRestoreAndNavigate() = runBlocking {
        val repo = app.repo
        val qs = seed(repo)
        val host = FakeHost()
        val t = tools(repo, host, current = qs[0])
        val (ex, exo) = t.tool("export_pdf", """{"subject":"高等数学"}""")
        assertEquals(3, ex.getInt("count"))
        assertEquals(3, (host.navs.last() as AgentNav.Export).ids.size)
        assertNull(exo.action!!.undo)

        // 笔记本：没开时不传；开了走原来的上传（排队 + flushNotebook）
        assertFalse(t.tool("send_to_notebook").first.getBoolean("ok"))
        val nb = FakeNb()
        repo.prefs.notebookEnabled = true; repo.prefs.notebookAuthorized = true
        repo.notebookApi = { nb }
        repo.notebookPdf = { list, _, _, _ -> list.joinToString { it.id }.toByteArray() }
        val (sn, _) = t.tool("send_to_notebook")
        assertEquals(1, sn.getInt("uploaded"))
        assertEquals(1, nb.uploads.size)
        assertTrue(NbSource.isSourceName(repo.dao.get(qs[0].id)!!.notebookSource))
        assertEquals("已在笔记本里的不重传", 0, t.tool("send_to_notebook").first.getInt("uploaded"))
        assertEquals(1, nb.uploads.size)

        // 同步：没登录时说明原因，不碰登录
        repo.prefs.signedIn = false
        assertFalse(t.tool("sync_now").first.getBoolean("ok"))

        // 恢复备份：先确认 → 选文件 → 合并；撤销把备份带来的题删掉
        val backup = JSONObject(String(repo.backupJson(false)))
        val extra = Question(id = UUID.randomUUID().toString(), serial = 99, subject = "高等数学", subjectId = repo.subjectByName("高等数学")!!.id,
            text = "备份里的题", createdAt = 1, updatedAt = System.currentTimeMillis() + 60_000)
        backup.getJSONArray("questions").put(Codec.toJson(extra, emptyList(), listOf(ChatMsg(questionId = extra.id, role = "user", content = "hi", at = 1))))
        host.answer = false
        assertTrue(t.tool("restore_backup").first.getBoolean("cancelled"))
        host.answer = true
        host.file = null
        assertTrue("没选文件", t.tool("restore_backup").first.getBoolean("cancelled"))
        host.file = backup.toString().toByteArray()
        val (rs, ro) = t.tool("restore_backup")
        assertTrue(rs.getBoolean("ok"))
        assertTrue(repo.questions.first().any { it.text == "备份里的题" })
        ro.action!!.undo!!()
        assertFalse(repo.questions.first().any { it.text == "备份里的题" })
        assertEquals(5, repo.questions.first().size)

        // 跳转
        t.tool("open_page", """{"page":"notebook","subject":"线性代数"}""")
        assertEquals(AgentNav.Book("线性代数"), host.navs.last())
        t.tool("open_page", """{"page":"question","no":"${qs[3].ref}"}""")
        assertEquals(AgentNav.Question(qs[3].id), host.navs.last())
        t.tool("open_page", """{"page":"backup"}""")
        assertEquals(AgentNav.Page("backup"), host.navs.last())
        assertFalse(t.tool("open_page", """{"page":"ai_settings"}""").first.getBoolean("ok"))
    }

    @Test fun freeChatCreateAndUndoRestoresConversation() = runBlocking {
        val repo = app.repo
        repo.completeSubjectSetup(listOf("高等数学"))
        val id = repo.createFreeChat("求 ∫ln x dx", null)
        repo.dao.insertChat(ChatMsg(questionId = id, role = "user", content = "讲讲", at = 1))
        repo.dao.insertChat(ChatMsg(questionId = id, role = "assistant", content = "分部积分，答案：x ln x − x + C", at = 2))
        val host = FakeHost()
        val ctx = AgentContext(id, null)
        val t = AppTools(repo, host, ctx)
        val (_, o) = t.execute(ToolCall("c", "create_question", """{"subject":"高等数学","knowledge":["分部积分"]}""")).let { JSONObject(it.result) to it }
        val q = repo.dao.all().single()
        assertEquals("求 ∫ln x dx", q.text)
        assertEquals("对话挪进新题，后面的回答也记在那里", q.id, ctx.chatId)
        assertEquals(AgentNav.Question(q.id, chat = true), host.navs.last())
        assertNull(repo.freeChat(id))
        o.action!!.undo!!()
        assertNotNull("撤销后随手问回来", repo.freeChat(id))
        assertEquals(2, repo.dao.chatFor(id).size)
        assertTrue(repo.dao.get(q.id)!!.deleted)
        assertEquals(AgentNav.FreeChat(id), host.navs.last())
    }
}
