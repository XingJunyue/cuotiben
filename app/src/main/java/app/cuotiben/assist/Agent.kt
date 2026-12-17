package app.cuotiben.assist

import app.cuotiben.sync.AiTurn
import app.cuotiben.sync.ChatModel
import app.cuotiben.sync.HttpError
import app.cuotiben.sync.ToolCall
import org.json.JSONArray
import org.json.JSONObject

/** 一次操作在对话里显示的一行（如「已标为已掌握 · No. 12」）；[undo] 不为空时显示「撤销」，[undoTtlMs] 后过期。 */
class ActionLine(val text: String, val undo: (suspend () -> Unit)? = null, val undoTtlMs: Long? = null)

/** 执行一个工具的结果：[result] 给模型看（JSON 文本，不存进对话）；[action] 不为空 = 真的做了一件事。 */
class ToolOutcome(val result: String, val action: ActionLine? = null)

/** 工具：给模型的说明（OpenAI tools 数组）+ 执行。 */
interface ToolExecutor {
    val schema: JSONArray
    suspend fun execute(call: ToolCall): ToolOutcome
}

/** 这一轮对话的上下文。[chatId] 可能在执行中变（随手问存成错题后对话挪进新题）；[questionId] = 「这道题」。 */
class AgentContext(var chatId: String, val questionId: String?) {
    /** 已执行（有操作记录）的次数。 */
    var executed = 0
    /** 已存进对话的中间文字条数。 */
    var persisted = 0
}

/**
 * @param text 最后一轮的文字
 * @param toolsRejected 接口拒绝了 tools，这一轮已退回普通聊天
 * @param hitCap 到了步数上限还想调工具，停下了
 */
class AgentResult(val text: String, val executed: Int, val toolsRejected: Boolean = false, val hitCap: Boolean = false)

/**
 * 助手的工具循环：模型 → 工具调用 → 执行 → 把结果喂回去 → 再问模型，直到模型只回文字，最多 [maxSteps] 轮工具调用。
 * [tools] 为 null 时就是普通聊天。接口拒绝 tools（4xx 且报错提到 tool/function；或 [run] 的 allowGenericFallback 时任何 4xx）
 * 时，第一轮退回不带工具再问一次，并通过 onToolsRejected 让调用方记住。
 */
class Agent(private val model: ChatModel, private val tools: ToolExecutor?, private val maxSteps: Int = MAX_STEPS) {
    companion object {
        const val MAX_STEPS = 8

        fun mentionsTools(e: HttpError) = Regex("tool|function", RegexOption.IGNORE_CASE).containsMatchIn(e.body)

        /** 这个错误像不像「不支持 tools」。401/403/429 是密钥、权限、限流，不算；404 只有明说 tool 才算（如「没有支持 tool use 的端点」）。 */
        fun isToolRejection(e: HttpError, allowGeneric: Boolean): Boolean {
            if (e.code !in 400..499 || e.code == 401 || e.code == 403 || e.code == 429) return false
            return mentionsTools(e) || (allowGeneric && e.code != 404)
        }

        fun assistantWithCalls(content: String, calls: List<ToolCall>): JSONObject = JSONObject().put("role", "assistant")
            .put("content", if (content.isBlank()) JSONObject.NULL else content)
            .put("tool_calls", JSONArray().apply {
                calls.forEach { c -> put(JSONObject().put("id", c.id).put("type", "function").put("function", JSONObject().put("name", c.name).put("arguments", c.args))) }
            })

        fun toolMessage(id: String, result: String): JSONObject = JSONObject().put("role", "tool").put("tool_call_id", id).put("content", result)
    }

    suspend fun run(
        messages: JSONArray,
        allowGenericFallback: Boolean,
        onText: (String) -> Unit,
        onInterim: suspend (String) -> Unit = {},
        onAction: suspend (ActionLine) -> Unit = {},
        onToolsRejected: () -> Unit = {},
    ): AgentResult {
        var executed = 0
        var step = 0
        while (true) {
            val useTools = tools != null
            val sb = StringBuilder()
            val turn: AiTurn = try {
                model.turn(messages, if (useTools) tools!!.schema else null) { sb.append(it); onText(sb.toString()) }
            } catch (e: HttpError) {
                if (!useTools || step > 0 || sb.isNotEmpty() || !isToolRejection(e, allowGenericFallback)) throw e
                // 不支持工具：不带工具再问一次。报错明说了 tool 的立刻记住；没明说的，去掉工具就成功才记住
                val explicit = mentionsTools(e)
                if (explicit) onToolsRejected()
                onText("")
                val sb2 = StringBuilder()
                val plain = model.turn(messages, null) { sb2.append(it); onText(sb2.toString()) }
                if (!explicit) onToolsRejected()
                return AgentResult(plain.content, 0, toolsRejected = true)
            }
            if (!useTools || turn.toolCalls.isEmpty()) return AgentResult(turn.content, executed)
            if (step >= maxSteps) return AgentResult(turn.content, executed, hitCap = true)
            if (turn.content.isNotBlank()) onInterim(turn.content)
            messages.put(assistantWithCalls(turn.content, turn.toolCalls))
            for (c in turn.toolCalls) {
                val out = try { tools!!.execute(c) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    ToolOutcome(JSONObject().put("ok", false).put("error", "执行出错：" + (e.message ?: e.javaClass.simpleName).take(120)).toString())
                }
                out.action?.let { executed++; onAction(it) }
                messages.put(toolMessage(c.id, out.result))
            }
            step++
        }
    }
}
