package app.cuotiben

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.assist.ActionLine
import app.cuotiben.assist.Agent
import app.cuotiben.assist.ToolExecutor
import app.cuotiben.assist.ToolOutcome
import app.cuotiben.data.ChatMsg
import app.cuotiben.data.Codec
import app.cuotiben.data.Draft
import app.cuotiben.data.FreeChat
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import app.cuotiben.sync.AiTurn
import app.cuotiben.sync.ChatModel
import app.cuotiben.sync.HttpError
import app.cuotiben.sync.ToolCall
import app.cuotiben.sync.TurnAccumulator
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 0.4.0 助手的工具循环：解析 tool_calls、循环与步数上限、不支持工具时退回聊天、经 Repo 跑一整轮（操作记录、撤销、确认卡片）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AgentLoopTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()

    /** 假模型：按顺序返回 [script] 里的回答；记下每次收到的消息和是否带了工具。 */
    class FakeModel(private val script: (call: Int, messages: JSONArray, tools: JSONArray?) -> AiTurn) : ChatModel {
        val calls = mutableListOf<Pair<JSONArray, JSONArray?>>()
        override suspend fun turn(messages: JSONArray, tools: JSONArray?, onText: (String) -> Unit): AiTurn {
            calls += JSONArray(messages.toString()) to tools
            val t = script(calls.size, messages, tools)
            if (t.content.isNotEmpty()) onText(t.content)
            return t
        }
    }

    private fun call(name: String, args: String, id: String = "c_$name") = ToolCall(id, name, args)

    private suspend fun waitIdle(repo: Repo, id: String) {
        val t0 = System.currentTimeMillis()
        while (repo.chatLive.containsKey(id) && System.currentTimeMillis() - t0 < 10_000) delay(20)
        assertFalse("助手这一轮应结束", repo.chatLive.containsKey(id))
    }

    @Test fun accumulatesStreamingToolCallDeltas() {
        val acc = TurnAccumulator()
        val lines = listOf(
            """data: {"choices":[{"delta":{"role":"assistant","content":"好的，"}}]}""",
            """data: {"choices":[{"delta":{"content":"我来查。"}}]}""",
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_a","type":"function","function":{"name":"search_questions","arguments":""}}]}}]}""",
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"subject\":"}}]}}]}""",
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"高等数学\"}"}}]}}]}""",
            """data: {"choices":[{"delta":{"tool_calls":[{"index":1,"id":"call_b","function":{"name":"get_review_due","arguments":"{}"}}]}}]}""",
            "",
            "data: [DONE]",
        )
        val text = StringBuilder()
        for (l in lines) { val p = acc.feedLine(l) ?: break; text.append(p) }
        val t = acc.result()
        assertEquals("好的，我来查。", text.toString())
        assertEquals(2, t.toolCalls.size)
        assertEquals(ToolCall("call_a", "search_questions", "{\"subject\":\"高等数学\"}"), t.toolCalls[0])
        assertEquals("get_review_due", t.toolCalls[1].name)

        // 不流式：整段 JSON 的 message.tool_calls（参数给成对象、没有 id 的也能读）
        val whole = TurnAccumulator()
        whole.feed(JSONObject("""{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"type":"function","function":{"name":"set_mastered","arguments":{"mastered":true}}}]}}]}"""))
        val w = whole.result()
        assertEquals("", w.content)
        assertEquals("set_mastered", w.toolCalls.single().name)
        assertEquals("call_0", w.toolCalls.single().id)
        assertEquals(true, JSONObject(w.toolCalls.single().args).getBoolean("mastered"))
    }

    @Test fun loopExecutesToolsAndFeedsResultsBack() = runBlocking {
        val executed = mutableListOf<String>()
        val tools = object : ToolExecutor {
            override val schema = JSONArray().put(JSONObject().put("type", "function"))
            override suspend fun execute(call: ToolCall): ToolOutcome {
                executed += call.name
                return if (call.name == "set_mastered") ToolOutcome("""{"ok":true}""", ActionLine("已标为已掌握 · No. 1"))
                else ToolOutcome("""{"ok":true,"total":1}""")
            }
        }
        val model = FakeModel { n, _, _ ->
            when (n) {
                1 -> AiTurn("先查一下。", listOf(call("search_questions", "{}")))
                2 -> AiTurn("", listOf(call("set_mastered", """{"mastered":true}""")))
                else -> AiTurn("好了，No. 1 标为已掌握。", emptyList())
            }
        }
        val interim = mutableListOf<String>(); val actions = mutableListOf<String>()
        val res = Agent(model, tools).run(JSONArray().put(JSONObject().put("role", "user").put("content", "把这题标掌握")), true,
            onText = {}, onInterim = { interim += it }, onAction = { actions += it.text })
        assertEquals("好了，No. 1 标为已掌握。", res.text)
        assertEquals(listOf("search_questions", "set_mastered"), executed)
        assertEquals(1, res.executed)
        assertEquals(listOf("先查一下。"), interim)
        assertEquals(listOf("已标为已掌握 · No. 1"), actions)
        // 第三次请求里：assistant(tool_calls) + tool 结果都喂回去了，且每次都带着工具
        val third = model.calls[2].first
        val roles = (0 until third.length()).map { third.getJSONObject(it).getString("role") }
        assertEquals(listOf("user", "assistant", "tool", "assistant", "tool"), roles)
        assertEquals("c_set_mastered", third.getJSONObject(4).getString("tool_call_id"))
        assertEquals("set_mastered", third.getJSONObject(3).getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function").getString("name"))
        assertTrue(model.calls.all { it.second != null })
    }

    @Test fun loopStopsAtStepCap() = runBlocking {
        var n = 0
        val tools = object : ToolExecutor {
            override val schema = JSONArray()
            override suspend fun execute(call: ToolCall): ToolOutcome { n++; return ToolOutcome("{}") }
        }
        val model = FakeModel { _, _, _ -> AiTurn("", listOf(call("search_questions", "{}"))) }
        val res = Agent(model, tools).run(JSONArray(), true, onText = {})
        assertTrue(res.hitCap)
        assertEquals(Agent.MAX_STEPS, n)
        assertEquals(Agent.MAX_STEPS + 1, model.calls.size)
    }

    @Test fun fallsBackToPlainChatWhenProviderRejectsTools() = runBlocking {
        val model = FakeModel { _, _, tools ->
            if (tools != null) throw HttpError(400, """{"error":{"message":"tools is not supported for this model"}}""")
            AiTurn("普通回答", emptyList())
        }
        var remembered = 0
        val tools = object : ToolExecutor {
            override val schema = JSONArray()
            override suspend fun execute(call: ToolCall) = ToolOutcome("{}")
        }
        val res = Agent(model, tools).run(JSONArray(), allowGenericFallback = false, onText = {}, onToolsRejected = { remembered++ })
        assertEquals("普通回答", res.text)
        assertTrue(res.toolsRejected)
        assertEquals(1, remembered)

        // 没提到 tools 的 400：带图（不许泛化）时原样抛出，交给看图回退
        val vision = FakeModel { _, _, _ -> throw HttpError(400, "image_url not supported") }
        val thrown = runCatching { Agent(vision, tools).run(JSONArray(), allowGenericFallback = false, onText = {}) }.exceptionOrNull()
        assertTrue(thrown is HttpError)
        // 401 永远不当作「不支持工具」
        val auth = FakeModel { _, _, _ -> throw HttpError(401, "invalid api key for tools") }
        assertTrue(runCatching { Agent(auth, tools).run(JSONArray(), allowGenericFallback = true, onText = {}) }.exceptionOrNull() is HttpError)
        // 泛化回退：去掉工具就成功才记住
        var gen = 0
        val generic = FakeModel { _, _, t -> if (t != null) throw HttpError(422, "bad request") else AiTurn("ok", emptyList()) }
        assertEquals("ok", Agent(generic, tools).run(JSONArray(), allowGenericFallback = true, onText = {}, onToolsRejected = { gen++ }).text)
        assertEquals(1, gen)
    }

    @Test fun repoRunsToolInQuestionChatWithUndoAndRemembersNoToolsProvider() = runBlocking {
        val repo = app.repo
        repo.completeSubjectSetup(listOf("高等数学"))
        val q = repo.save(Draft(subject = "高等数学", text = "求 lim sinx/x"))
        val model = FakeModel { n, _, tools ->
            assertNotNull("支持工具时每轮都带工具", tools)
            if (n == 1) AiTurn("", listOf(call("set_mastered", """{"mastered":true}"""))) else AiTurn("已经帮你标好了。", emptyList())
        }
        repo.chatModel = { model }
        repo.sendChat(q.id, "这题我会了，标成已掌握")
        waitIdle(repo, q.id)
        val sys = model.calls[0].first.getJSONObject(0).getString("content")
        assertTrue(sys.contains("你还能操作错题本 App") && sys.contains("当前对话所在的题是 No. ${q.serial}"))
        assertTrue("「这道题」默认就是当前题", repo.dao.get(q.id)!!.archived)
        val msgs = repo.dao.chatFor(q.id)
        assertEquals(listOf("user", "assistant", "assistant"), msgs.map { it.role })
        val action = msgs[1]
        assertEquals(Repo.CHAT_ACTION, action.kind)
        assertEquals("已标为已掌握 · No. ${q.serial}", action.content)
        assertEquals("已经帮你标好了。", msgs[2].content)
        assertFalse("对话里不存原始工具 JSON", msgs.any { it.content.contains("tool_call") || it.content.contains("\"mastered\"") })
        // 对话随题目同步：Drive 文件里的 chat 只有可读文字
        val json = Codec.toJson(repo.dao.get(q.id)!!, emptyList(), msgs)
        assertEquals("action", json.getJSONArray("chat").getJSONObject(1).getString("k"))

        // 撤销
        assertTrue(repo.actionUndos.containsKey(action.id))
        assertTrue(repo.undoAction(action.id))
        assertFalse(repo.dao.get(q.id)!!.archived)
        assertTrue(repo.dao.chatMsg(action.id)!!.content.endsWith(Repo.UNDONE_SUFFIX))
        assertFalse("撤销只能一次", repo.undoAction(action.id))

        // 下一轮发给模型时，操作记录变成一句「已执行」，并入助手消息
        val built = Repo.chatMessages(q, repo.dao.chatFor(q.id), emptyList())
        val asst = (0 until built.length()).map { built.getJSONObject(it) }.filter { it.getString("role") == "assistant" }
        assertEquals(1, asst.size)
        assertTrue(asst[0].getString("content").contains("〔已执行操作：已标为已掌握"))

        // 换成不支持工具的接口：退回普通聊天，并记住（下一次直接不带工具）
        val plain = FakeModel { _, _, tools -> if (tools != null) throw HttpError(400, "function calling is not supported") else AiTurn("普通讲解", emptyList()) }
        repo.chatModel = { plain }
        repo.sendChat(q.id, "再讲一遍")
        waitIdle(repo, q.id)
        assertEquals("普通讲解", repo.dao.chatFor(q.id).last().content)
        assertFalse(repo.toolsSupported())
        repo.sendChat(q.id, "谢谢")
        waitIdle(repo, q.id)
        assertNull("记住后不再带工具", plain.calls.last().second)
        assertEquals(3, plain.calls.size)
    }

    @Test fun destructiveToolWaitsForConfirmCard() = runBlocking {
        val repo = app.repo
        val q = repo.save(Draft(subject = "线性代数", text = "求行列式"))
        val model = FakeModel { n, _, _ -> if (n == 1) AiTurn("", listOf(call("delete_questions", "{}"))) else AiTurn("处理完了。", emptyList()) }
        repo.chatModel = { model }
        repo.sendChat(q.id, "删掉这道题")
        val t0 = System.currentTimeMillis()
        while (repo.agentConfirms[q.id] == null && System.currentTimeMillis() - t0 < 5000) delay(20)
        val card = repo.agentConfirms[q.id]
        assertNotNull("删除前应弹确认卡片", card)
        assertTrue(card!!.title.contains("删除 1 道"))
        assertNotNull("没点确定前不删", repo.dao.get(q.id)?.takeIf { !it.deleted })
        card.answer(false)
        waitIdle(repo, q.id)
        assertFalse(repo.dao.get(q.id)!!.deleted)
        val tool = model.calls[1].first.let { m -> m.getJSONObject(m.length() - 1) }
        assertTrue(tool.getString("content").contains("cancelled"))
        assertFalse("取消了就没有操作记录", repo.dao.chatFor(q.id).any { it.kind == Repo.CHAT_ACTION })
        assertNull(repo.agentConfirms[q.id])
    }

    @Test fun freeChatSaveMovesConversationAndContinuesThere() = runBlocking {
        val repo = app.repo
        repo.completeSubjectSetup(listOf("高等数学"))
        val id = repo.createFreeChat("求 ∫x eˣ dx", null)
        repo.dao.insertChat(ChatMsg(questionId = id, role = "user", content = "讲讲这道题", at = 1))
        repo.dao.insertChat(ChatMsg(questionId = id, role = "assistant", content = "分部积分。答案：(x−1)eˣ + C", at = 2))
        val model = FakeModel { n, _, _ ->
            if (n == 1) AiTurn("", listOf(call("create_question", """{"text":"求 ∫x eˣ dx","correct_answer":"(x−1)eˣ + C","error_causes":["方法不会"],"knowledge":["分部积分"],"subject":"高等数学"}""")))
            else AiTurn("已经存好了。", emptyList())
        }
        repo.chatModel = { model }
        repo.sendChat(id, "存成错题")
        val t0 = System.currentTimeMillis()
        while ((repo.chatLive.isNotEmpty()) && System.currentTimeMillis() - t0 < 10_000) delay(20)
        assertNull("随手问已挪走", repo.freeChat(id))
        val q = repo.dao.all().single { it.text == "求 ∫x eˣ dx" }
        assertEquals("高等数学", q.subject)
        assertEquals("(x−1)eˣ + C", q.correctAnswer)
        assertEquals("方法不会", q.errorCause)
        assertEquals("分部积分", q.knowledge)
        val msgs = repo.dao.chatFor(q.id)
        assertEquals("已经存好了。", msgs.last().content)
        assertTrue(msgs.any { it.kind == Repo.CHAT_ACTION && it.content.startsWith("已存成错题 No. ${q.serial}") })
        assertTrue(FreeChat.isFree(id) && repo.dao.chatFor(id).isEmpty())
    }

    @Test fun chatMessagesNeverCarryToolJson() {
        val q = Question(id = "x", serial = 3, subject = "数学", text = "t", createdAt = 0, updatedAt = 0)
        val h = listOf(
            ChatMsg(questionId = "x", role = "user", content = "标掌握", at = 1),
            ChatMsg(questionId = "x", role = "assistant", content = "已标为已掌握 · No. 3", at = 2, kind = Repo.CHAT_ACTION),
            ChatMsg(questionId = "x", role = "assistant", content = "好了", at = 3),
            ChatMsg(questionId = "x", role = "user", content = "谢谢", at = 4),
        )
        val m = Repo.chatMessages(q, h, emptyList(), agent = Repo.AGENT_RULES)
        assertEquals(listOf("system", "user", "assistant", "user"), (0 until m.length()).map { m.getJSONObject(it).getString("role") })
        assertTrue(m.getJSONObject(0).getString("content").contains("你还能操作错题本 App"))
        assertEquals("〔已执行操作：已标为已掌握 · No. 3〕\n\n好了", m.getJSONObject(2).getString("content"))
    }
}
