package app.cuotiben.assist

import app.cuotiben.data.Analysis
import app.cuotiben.data.Dim
import app.cuotiben.data.Draft
import app.cuotiben.data.ErrorCause
import app.cuotiben.data.Exam
import app.cuotiben.data.FreeChat
import app.cuotiben.data.QFilter
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import app.cuotiben.data.Shelf
import app.cuotiben.data.Subject
import app.cuotiben.data.Subjects
import app.cuotiben.data.joinList
import app.cuotiben.data.splitList
import app.cuotiben.fsrs.Rating
import app.cuotiben.sync.ToolCall
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** 助手要求界面做的跳转（界面层翻译成具体页面）。 */
sealed interface AgentNav {
    data class Question(val id: String, val chat: Boolean = false) : AgentNav
    /** 错题页里的一本错题本（[key] 见 [Shelf.keyOf]）。 */
    data class Book(val key: String) : AgentNav
    /** 页面：me / notebook / backup / subjects / exams / review / stats。 */
    data class Page(val page: String) : AgentNav
    data class Review(val ids: List<String>, val title: String) : AgentNav
    data class Export(val ids: List<String>) : AgentNav
    /** 「助手」栏里的一串随手问。 */
    data class FreeChat(val id: String) : AgentNav
}

/** 工具需要界面配合的地方：确认卡片、跳转、选备份文件（测试里换成假的）。 */
interface AgentHost {
    /** 在对话里弹确认卡片，等用户点「确定/取消」。 */
    suspend fun confirm(title: String, detail: String, confirmLabel: String): Boolean
    fun navigate(to: AgentNav)
    /** 让用户选一个 JSON 备份文件；取消返回 null。 */
    suspend fun pickBackupFile(): ByteArray?
}

/**
 * 助手能调用的全部工具，映射到 [Repo] 里已有的功能。不碰登录 / OAuth、API 密钥、AI 接口设置和账号设置。
 *
 * 需要确认（弹卡片）：任何删除、一次改动 3 道以上、删科目、恢复备份。能撤销的操作都在对话里记一行带「撤销」。
 */
class AppTools(private val repo: Repo, private val host: AgentHost, private val ctx: AgentContext, private val now: () -> Long = { System.currentTimeMillis() }) : ToolExecutor {

    companion object {
        /** 一次改动超过这么多道题要先确认。 */
        const val BULK_CONFIRM_OVER = 3
        /** 助手删的题这么久之内可以撤销（到时才真正删除；同步会删掉云端图片，删了就回不来）。 */
        const val DELETE_UNDO_MS = 120_000L
        const val LIST_LIMIT = 20
        const val LIST_MAX = 50

        private fun p(type: String, desc: String) = JSONObject().put("type", type).put("description", desc)
        private fun arr(desc: String, item: String = "string") = JSONObject().put("type", "array").put("items", JSONObject().put("type", item)).put("description", desc)
        private fun en(desc: String, vararg v: String) = JSONObject().put("type", "string").put("enum", JSONArray(v.toList())).put("description", desc)
        private fun fn(name: String, desc: String, props: JSONObject, required: List<String> = emptyList()) = JSONObject().put("type", "function")
            .put("function", JSONObject().put("name", name).put("description", desc).put("parameters",
                JSONObject().put("type", "object").put("properties", props).apply { if (required.isNotEmpty()) put("required", JSONArray(required)) }))

        /** 0.5.3 起每科各自从 1 编号：引用题目要带科目（或用题目 id）。 */
        private const val REF_RULE = "每科各自从 1 编号，写成「科目 No. 编号」（如「高等数学 No. 3」）或题目 id；只写数字时默认当前对话所在的科目，跨科重号会报错"
        private val NO = p("string", "哪道题：$REF_RULE；不填 = 当前对话所在的题")
        private val NOS = arr("哪些题：$REF_RULE；不填 = 当前对话所在的题")
        private val CAUSES = "错因只能从这些里选：" + ErrorCause.all.joinToString("、")

        /** 查询条件（搜索、导出、复习共用）。 */
        private fun filterProps() = JSONObject()
            .put("query", p("string", "关键词（在题目、答案、笔记、标签、知识点里找；空格分开多个词）"))
            .put("subject", p("string", "科目名"))
            .put("knowledge", p("string", "知识点（包含即可）"))
            .put("tag", p("string", "标签"))
            .put("error_cause", p("string", CAUSES))
            .put("days", p("integer", "只看最近 N 天记的"))
            .put("from", p("string", "记录日期起，yyyy-MM-dd"))
            .put("to", p("string", "记录日期止，yyyy-MM-dd"))
            .put("mastered", p("boolean", "true 只看已掌握 / false 只看学习中；不填 = 都要"))
            .put("due_only", p("boolean", "只看现在到期要复习的"))

        val SCHEMA: JSONArray = JSONArray()
            // —— 查询 ——
            .put(fn("search_questions", "按条件查错题（也用来列出某一科错题本里的题）。返回编号、科目、题目开头、知识点、错因、是否已掌握。",
                filterProps().put("limit", p("integer", "最多返回几道，默认 20，最多 50"))))
            .put(fn("get_question", "看一道题的完整内容：题目、我的错解、正确答案、笔记、标签、知识点、错因、复习情况。", JSONObject().put("no", NO)))
            .put(fn("list_subjects", "列出科目（书架上的错题本）：每本学习中、到期、已掌握的题数。", JSONObject().put("include_empty", p("boolean", "也列出还没有题的科目，默认 true"))))
            .put(fn("get_stats", "学习统计和弱点：今天要复习/已复习、记得的比例、连续天数，以及按维度排的弱点（错误率高、难、常忘的在前）。",
                JSONObject().put("dimension", en("弱点按什么分组，默认知识点", "knowledge", "subject", "error_cause", "tag")).put("subject", p("string", "只看这一科"))))
            .put(fn("get_review_due", "今天要复习的题：现在到期的列表、今天总数，以及考前冲刺的安排。", JSONObject().put("limit", p("integer", "列出几道，默认 10"))))
            .put(fn("list_exams", "列出考试和倒计时。", JSONObject().put("include_past", p("boolean", "也列出已经考完的，默认 false"))))
            // —— 新建 ——
            .put(fn("create_question", "记一道新错题。在随手问里（from_conversation 默认 true）会把这串对话和照片一起存成错题；在题目对话里会新建一道独立的题（比如刚出的同类题）。请根据对话填好各项。",
                JSONObject().put("text", p("string", "题目文字")).put("wrong_answer", p("string", "学生的错误答案"))
                    .put("correct_answer", p("string", "正确答案（简洁）")).put("note", p("string", "笔记/讲解要点"))
                    .put("error_causes", arr(CAUSES)).put("knowledge", arr("1 到 4 个知识点")).put("tags", arr("标签"))
                    .put("subject", p("string", "科目名（尽量用学生已有的科目；不填就自动归类）"))
                    .put("from_conversation", p("boolean", "随手问里是否把整串对话和照片一起存进去，默认 true"))))
            // —— 修改 ——
            .put(fn("update_question", "修改一道题。只填要改的项。",
                JSONObject().put("no", NO).put("text", p("string", "新的题目文字")).put("wrong_answer", p("string", "新的错误答案"))
                    .put("correct_answer", p("string", "新的正确答案")).put("note", p("string", "替换整段笔记")).put("append_note", p("string", "追加到笔记末尾"))
                    .put("tags", arr("替换全部标签")).put("add_tags", arr("追加标签")).put("knowledge", arr("替换全部知识点")).put("add_knowledge", arr("追加知识点"))
                    .put("error_causes", arr("替换错因。$CAUSES")).put("subject", p("string", "改到这个科目（没有就新建）"))))
            .put(fn("set_mastered", "把题标为已掌握（归档，不再出现在复习里）或取消已掌握。", JSONObject().put("nos", NOS).put("mastered", p("boolean", "true 标为已掌握，false 取消")), listOf("mastered")))
            .put(fn("bulk_edit", "批量修改多道题：改科目、加/删标签、加/删知识点、加/删错因。",
                JSONObject().put("nos", NOS).put("subject", p("string", "改到这个科目（没有就新建）"))
                    .put("add_tags", arr("追加标签")).put("remove_tags", arr("去掉标签")).put("add_knowledge", arr("追加知识点")).put("remove_knowledge", arr("去掉知识点"))
                    .put("add_error_causes", arr("追加错因。$CAUSES")).put("remove_error_causes", arr("去掉错因")), listOf("nos")))
            .put(fn("delete_questions", "删除错题（会先弹确认卡片）。", JSONObject().put("nos", NOS)))
            // —— 复习 ——
            .put(fn("start_review", "打开复习页开始一轮复习。可按科目、知识点筛，或挑弱点题。",
                JSONObject().put("subject", p("string", "科目名")).put("knowledge", p("string", "知识点"))
                    .put("weak", p("boolean", "挑弱点分最高的题（不管到没到期）")).put("due_only", p("boolean", "只复习到期的；只给科目时默认 true"))
                    .put("limit", p("integer", "最多几道，默认 20"))))
            .put(fn("start_quiz", "出同类题考学生之前调用：返回原题内容。之后你自己出一道考查同一方法的新题，等学生作答。", JSONObject().put("no", NO)))
            .put(fn("record_review", "学生答完你出的同类题后，按他的表现给原题记一次复习（和复习页的评分一样，影响下次复习时间）。",
                JSONObject().put("no", NO).put("rating", en("again 不会 / hard 模糊 / good 会了 / easy 很熟", "again", "hard", "good", "easy")), listOf("rating")))
            // —— 考试 ——
            .put(fn("save_exam", "新建或修改一场考试（倒计时和考前冲刺按它排）。给 id 或已有考试的名字就是修改。",
                JSONObject().put("id", p("string", "要修改的考试 id（list_exams 里有）")).put("name", p("string", "考试名"))
                    .put("date", p("string", "考试日期 yyyy-MM-dd")).put("subjects", arr("考试范围（科目名，至少一科；新建考试必填）"))))
            .put(fn("delete_exam", "删除一场考试（会先确认）。", JSONObject().put("id", p("string", "考试 id")).put("name", p("string", "考试名"))))
            // —— 科目 ——
            .put(fn("add_subject", "新建一门科目。", JSONObject().put("name", p("string", "科目名")), listOf("name")))
            .put(fn("rename_subject", "给科目改名（题目跟着改）。", JSONObject().put("name", p("string", "现在的名字")).put("new_name", p("string", "新名字")), listOf("name", "new_name")))
            .put(fn("move_subject", "调整科目在书架上的顺序。", JSONObject().put("name", p("string", "科目名")).put("position", p("integer", "挪到第几位（从 1 开始）")), listOf("name", "position")))
            .put(fn("delete_subject", "删除科目（会先确认）。科目里有题时必须给 move_to，题目挪过去。",
                JSONObject().put("name", p("string", "要删的科目")).put("move_to", p("string", "题目挪到哪一科")), listOf("name")))
            // —— 导出与同步 ——
            .put(fn("export_pdf", "按条件选好题，打开导出 PDF 页（学生点「导出」选保存位置）。可以给编号列表，或用查询条件。",
                filterProps().put("nos", arr("哪些题（$REF_RULE）"))))
            .put(fn("send_to_notebook", "把题传到笔记本（和「问助手」里的笔记本上传是同一套）。已在笔记本里的题不重复传。",
                JSONObject().put("nos", arr("哪些题（$REF_RULE）；不填且不给科目 = 当前这道题")).put("subject", p("string", "传这一科所有还没进笔记本的题"))))
            .put(fn("sync_now", "立即同步到学生选的同步位置（Google Drive / 坚果云 / 百度网盘之一）。", JSONObject().put("reason", p("string", "可不填"))))
            .put(fn("restore_backup", "从 JSON 备份文件恢复（会先确认，然后让学生选文件；按修改时间合并）。", JSONObject().put("reason", p("string", "可不填"))))
            // —— 跳转 ——
            .put(fn("open_page", "打开 App 里的页面。",
                JSONObject().put("page", en("question 一道题 / notebook 某一科的错题本 / settings 「我的」 / notebook_settings 笔记本设置 / backup 备份与恢复 / sync_settings 同步设置 / subjects 科目管理 / exams 考试 / review 复习页 / stats 统计页",
                    "question", "notebook", "settings", "notebook_settings", "backup", "sync_settings", "subjects", "exams", "review", "stats"))
                    .put("no", p("string", "page=question 时是哪道题（$REF_RULE）；不填 = 当前这道")).put("subject", p("string", "page=notebook 时的科目名")), listOf("page")))

        private fun ok(o: JSONObject = JSONObject()) = o.put("ok", true).toString()
        private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg).toString()
        private fun cancelled() = JSONObject().put("ok", false).put("cancelled", true).put("message", "学生取消了，没有执行").toString()

        fun day(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(t))
        fun parseDay(s: String?): Long? = s?.trim()?.takeIf { it.isNotEmpty() }?.let { t ->
            runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).apply { isLenient = false }.parse(t)!!.time }.getOrNull()
        }
        fun ratingOf(s: String): Rating? = when (s.trim().lowercase()) { "again" -> Rating.Again; "hard" -> Rating.Hard; "good" -> Rating.Good; "easy" -> Rating.Easy; else -> null }
        fun ratingLabel(r: Rating) = when (r) { Rating.Again -> "不会"; Rating.Hard -> "模糊"; Rating.Good -> "会了"; Rating.Easy -> "很熟" }

        fun strList(a: JSONObject, k: String): List<String>? {
            if (!a.has(k) || a.isNull(k)) return null
            val v = a.opt(k)
            return when (v) {
                is JSONArray -> (0 until v.length()).map { v.optString(it).trim() }.filter { it.isNotEmpty() }
                is String -> splitList(v)
                else -> null
            }
        }
        fun str(a: JSONObject, k: String): String? = if (!a.has(k) || a.isNull(k)) null else a.optString(k).trim()
        fun bool(a: JSONObject, k: String): Boolean? = if (!a.has(k) || a.isNull(k)) null else when (val v = a.opt(k)) {
            is Boolean -> v; is String -> v.equals("true", true); is Number -> v.toInt() != 0; else -> null
        }
        /** 编号：12、"12"、"No. 12"、"高等数学 No. 12" 都行（取最后一个数字，科目名里可能带数字）。 */
        fun serialOf(v: Any?): Int? = when (v) {
            is Number -> v.toInt()
            is String -> Regex("\\d+").findAll(v).lastOrNull()?.value?.toIntOrNull()
            else -> null
        }

        /** 解析结果：找到的题；或几道同号的题（没说科目、跨科重号）。 */
        class Ref(val q: Question?, val ambiguous: List<Question> = emptyList())

        /**
         * 一个题目引用 → 题目。认：题目 id（或 id 前 8 位）、「高等数学 No. 3」「高数 3」、纯数字。
         * 纯数字：全部科目里只有一道就是它；有几道时先取 [preferSid]（当前对话所在的科目），否则算有歧义。
         */
        fun resolveRef(item: Any?, all: List<Question>, subjects: List<Subject>, preferSid: String?): Ref {
            if (item is String) {
                val t = item.trim()
                all.firstOrNull { it.id == t }?.let { return Ref(it) }
                if (t.length >= 8 && Regex("[0-9a-fA-F-]+").matches(t)) all.filter { it.id.startsWith(t) }.singleOrNull()?.let { return Ref(it) }
            }
            val n = serialOf(item) ?: return Ref(null)
            val cands = all.filter { it.serial == n }
            val subjText = (item as? String)?.let { v ->
                val m = Regex("\\d+").findAll(v).last()
                v.substring(0, m.range.first).replace(Regex("(?i)no\\.?"), "").trim(' ', '·', '#', '＃', '第', ':', '：', '-', ',', '，', '　')
            }.orEmpty()
            if (subjText.isNotEmpty()) {
                val subj = findSubject(subjects, subjText)
                val l = if (subj != null) cands.filter { it.subjectId == subj.id || it.subject == subj.name } else cands.filter { it.subject.contains(subjText) }
                return if (l.size == 1) Ref(l[0]) else Ref(null, l)
            }
            if (cands.size == 1) return Ref(cands[0])
            preferSid?.let { sid -> cands.firstOrNull { it.subjectId == sid }?.let { return Ref(it) } }
            return Ref(null, cands)
        }

        fun ambiguousMsg(item: Any?, l: List<Question>): String =
            "「$item」在 ${l.joinToString("、") { it.subject }} 里都有（每科各自编号），请写成「科目 No. 编号」，如「${l[0].ref}」"

        /** 科目名宽松匹配：完全一致 → 忽略大小写 → 包含 → 简称（字按顺序都在，如「高数」→「高等数学」「线代」→「线性代数」）。 */
        fun findSubject(list: List<Subject>, name: String): Subject? {
            val n = Subjects.norm(name)
            if (n.isEmpty()) return null
            fun abbrev(full: String): Boolean { var i = 0; for (ch in full) if (i < n.length && ch == n[i]) i++; return n.length >= 2 && i == n.length }
            return Subjects.findByName(list, n) ?: list.firstOrNull { it.name.equals(n, true) }
                ?: list.firstOrNull { it.name.contains(n) || n.contains(it.name) } ?: list.firstOrNull { abbrev(it.name) }
        }

        /** 按查询条件筛题（纯函数，便于测试）。 */
        fun filter(qs: List<Question>, a: JSONObject, subjects: List<Subject>, now: Long): List<Question> {
            val mastered = bool(a, "mastered")
            val base = QFilter(query = str(a, "query").orEmpty(), status = when (mastered) { true -> 1; false -> 0; null -> 2 }).apply(qs, now)
            val subj = str(a, "subject")?.takeIf { it.isNotEmpty() }
            val target = subj?.let { findSubject(subjects, it) }
            val kp = str(a, "knowledge")?.takeIf { it.isNotEmpty() }
            val tag = str(a, "tag")?.takeIf { it.isNotEmpty() }
            val cause = str(a, "error_cause")?.takeIf { it.isNotEmpty() }
            val days = if (a.has("days")) a.optInt("days", 0) else 0
            val from = parseDay(str(a, "from")); val to = parseDay(str(a, "to"))?.plus(24L * 3600 * 1000)
            val dueOnly = bool(a, "due_only") == true
            return base.filter { q ->
                (subj == null || (if (target != null) (q.subjectId == target.id || q.subject == target.name) else (q.subject.contains(subj) || Shelf.keyOf(q, subjects) == subj))) &&
                    (kp == null || q.knowledgeList.any { it.contains(kp, true) || kp.contains(it, true) }) &&
                    (tag == null || q.tagList.any { it.equals(tag, true) || it.contains(tag, true) }) &&
                    (cause == null || q.causeList.any { it == cause || it.contains(cause) }) &&
                    (days <= 0 || q.createdAt >= now - days * 24L * 3600 * 1000) &&
                    (from == null || q.createdAt >= from) && (to == null || q.createdAt < to) &&
                    (!dueOnly || (!q.archived && q.due <= now))
            }.sortedByDescending { it.createdAt }
        }

        fun brief(q: Question, now: Long): JSONObject = JSONObject().put("no", q.serial).put("subject", q.subject).put("ref", q.ref).put("id", q.id)
            .put("title", q.title.take(60)).put("knowledge", JSONArray(q.knowledgeList)).put("error_causes", JSONArray(q.causeList))
            .put("tags", JSONArray(q.tagList)).put("mastered", q.archived).put("has_image", q.hasImage)
            .put("created", day(q.createdAt)).put("next_review", if (q.archived) "已掌握" else if (q.due <= now) "现在到期" else day(q.due))

        fun nosText(qs: List<Question>): String = qs.sortedWith(compareBy({ it.subject }, { it.serial })).let { l ->
            l.take(5).joinToString("、") { it.ref } + if (l.size > 5) " 等 ${l.size} 道" else ""
        }
    }

    override val schema: JSONArray get() = SCHEMA

    override suspend fun execute(call: ToolCall): ToolOutcome {
        val a = runCatching { JSONObject(call.args.ifBlank { "{}" }) }.getOrElse { return ToolOutcome(err("参数不是合法的 JSON")) }
        return when (call.name) {
            "search_questions" -> search(a)
            "get_question" -> getQuestion(a)
            "list_subjects" -> listSubjects(a)
            "get_stats" -> stats(a)
            "get_review_due" -> reviewDue(a)
            "list_exams" -> listExams(a)
            "create_question" -> create(a)
            "update_question" -> update(a)
            "set_mastered" -> setMastered(a)
            "bulk_edit" -> bulkEdit(a)
            "delete_questions" -> deleteQuestions(a)
            "start_review" -> startReview(a)
            "start_quiz" -> startQuiz(a)
            "record_review" -> recordReview(a)
            "save_exam" -> saveExam(a)
            "delete_exam" -> deleteExam(a)
            "add_subject" -> addSubject(a)
            "rename_subject" -> renameSubject(a)
            "move_subject" -> moveSubject(a)
            "delete_subject" -> deleteSubject(a)
            "export_pdf" -> exportPdf(a)
            "send_to_notebook" -> sendToNotebook(a)
            "sync_now" -> syncNow()
            "restore_backup" -> restoreBackup()
            "open_page" -> openPage(a)
            else -> ToolOutcome(err("没有这个工具：${call.name}"))
        }
    }

    // ——————————————— 取题 ———————————————

    private suspend fun visible(): List<Question> = repo.questions.first()

    /** 最近一次找题失败的原因（跨科重号时给助手一句能照着改的话）。 */
    private var refError: String? = null
    private fun notFound() = ToolOutcome(err(refError ?: "找不到这道题"))

    /** 当前对话所在题目的科目（纯数字编号默认指它）。 */
    private suspend fun currentSid(all: List<Question>): String? = ctx.questionId?.let { id -> all.firstOrNull { it.id == id }?.subjectId }

    /** 一道题：id → 编号 no（科目 No. N / 数字）→ 当前这道。 */
    private suspend fun one(a: JSONObject): Question? {
        refError = null
        str(a, "id")?.takeIf { it.isNotEmpty() }?.let { id -> return visible().firstOrNull { it.id == id } }
        if (a.has("no") && !a.isNull("no")) {
            val all = visible()
            val item = a.opt("no")
            val r = resolveRef(item, all, repo.subjects, currentSid(all))
            if (r.q == null && r.ambiguous.size > 1) refError = ambiguousMsg(item, r.ambiguous)
            return r.q
        }
        val cur = ctx.questionId ?: return null
        return visible().firstOrNull { it.id == cur }
    }

    /** 多道题：nos（编号列表）→ 当前这道。返回（找到的，找不到的编号）。 */
    private suspend fun many(a: JSONObject, fallbackToCurrent: Boolean = true): Pair<List<Question>, List<String>> {
        val all = visible()
        val raw = a.opt("nos") ?: a.opt("no")
        val items: List<Any?> = when (raw) {
            is JSONArray -> (0 until raw.length()).map { raw.opt(it) }
            null, JSONObject.NULL -> emptyList()
            else -> listOf(raw)
        }
        if (items.isEmpty()) {
            val cur = ctx.questionId?.takeIf { fallbackToCurrent }?.let { id -> all.firstOrNull { it.id == id } }
            return listOfNotNull(cur) to emptyList()
        }
        val found = LinkedHashMap<String, Question>(); val missing = mutableListOf<String>()
        val sid = currentSid(all)
        for (item in items) {
            val r = resolveRef(item, all, repo.subjects, sid)
            val q = r.q
            if (q == null) missing += (if (r.ambiguous.size > 1) ambiguousMsg(item, r.ambiguous) else item.toString()) else found[q.id] = q
        }
        return found.values.toList() to missing
    }

    private fun missingNote(o: JSONObject, missing: List<String>): JSONObject = if (missing.isEmpty()) o else o.put("not_found", JSONArray(missing))

    // ——————————————— 查询 ———————————————

    private suspend fun search(a: JSONObject): ToolOutcome {
        val t = now()
        val l = filter(visible(), a, repo.subjects, t)
        val lim = (if (a.has("limit")) a.optInt("limit", LIST_LIMIT) else LIST_LIMIT).coerceIn(1, LIST_MAX)
        return ToolOutcome(ok(JSONObject().put("total", l.size).put("shown", minOf(lim, l.size)).put("questions", JSONArray(l.take(lim).map { brief(it, t) }))))
    }

    private suspend fun getQuestion(a: JSONObject): ToolOutcome {
        val q = one(a) ?: return notFound()
        val t = now()
        val logs = repo.dao.logsFor(q.id)
        val o = brief(q, t).put("text", q.text.take(1500)).put("wrong_answer", q.wrongAnswer.take(800)).put("correct_answer", q.correctAnswer.take(800))
            .put("correct_answer_is_ai_reference", q.aiAnswer)
            .put("note", q.note.take(1500)).put("images", q.imageList.size).put("reviews", logs.size).put("lapses", q.lapses)
            .put("last_rating", logs.lastOrNull()?.let { l -> Rating.values().firstOrNull { it.g == l.rating }?.let { ratingLabel(it) } } ?: JSONObject.NULL)
        return ToolOutcome(ok(JSONObject().put("question", o)))
    }

    private suspend fun listSubjects(a: JSONObject): ToolOutcome {
        val books = Shelf.books(visible(), repo.subjects, now())
        val withEmpty = bool(a, "include_empty") != false
        val out = JSONArray(books.filter { withEmpty || it.total > 0 }.map { b ->
            JSONObject().put("name", b.key).put("learning", b.active).put("due", b.due).put("mastered", b.archived)
        })
        return ToolOutcome(ok(JSONObject().put("subjects", out)))
    }

    private suspend fun stats(a: JSONObject): ToolOutcome {
        val t = now()
        val active = repo.activeQuestions.first()
        val logs = repo.dao.allLogs()
        val subj = str(a, "subject")?.takeIf { it.isNotEmpty() }
        val pool = if (subj == null) active else filter(active, JSONObject().put("subject", subj), repo.subjects, t)
        val today = Analysis.today(active, logs, t)
        val dim = when (str(a, "dimension")) { "subject" -> Dim.Subject; "error_cause" -> Dim.Cause; "tag" -> Dim.Tag; else -> Dim.Knowledge }
        val weak = Analysis.groups(pool, logs.groupBy { it.questionId }, dim).take(8).map { w ->
            JSONObject().put("key", w.key).put("count", w.count).put("error_rate", "${(w.errorRate * 100).toInt()}%").put("weakness", "%.2f".format(w.score))
        }
        return ToolOutcome(ok(JSONObject().put("learning", active.size).put("due_now", today.dueNow).put("due_today", today.dueToday)
            .put("reviewed_today", today.reviewedToday).put("retention_30d", today.retention?.let { "$it%" } ?: JSONObject.NULL)
            .put("streak_days", today.streak).put("added_this_week", today.addedThisWeek)
            .put("weak_by", dim.label).put("weak_points", JSONArray(weak))))
    }

    private suspend fun reviewDue(a: JSONObject): ToolOutcome {
        val t = now()
        val active = repo.activeQuestions.first()
        val due = active.filter { it.due <= t }.sortedBy { it.due }
        val lim = (if (a.has("limit")) a.optInt("limit", 10) else 10).coerceIn(1, LIST_MAX)
        val today = Analysis.today(active, repo.dao.allLogs(), t)
        val plan = Analysis.examPlan(repo.exams, active, repo.dao.allLogs(), t)
        val o = JSONObject().put("due_now", due.size).put("due_today", today.dueToday).put("reviewed_today", today.reviewedToday)
            .put("questions", JSONArray(due.take(lim).map { brief(it, t) }))
        if (plan != null) o.put("exam_plan", JSONObject().put("exam", plan.exam.name).put("days_left", plan.daysLeft).put("today_target", plan.target).put("done", plan.done).put("queue", plan.queue.size))
        val per = Analysis.examPlans(repo.exams, active, repo.dao.allLogs(), t)
        if (per.isNotEmpty()) o.put("exams", JSONArray(per.map { p -> JSONObject().put("exam", p.exam.name).put("subjects", JSONArray(p.exam.subjects))
            .put("days_left", p.daysLeft).put("questions_in_scope", p.pool).put("today_target", p.target).put("done", p.done).put("left_before_exam", p.unseen) }))
        return ToolOutcome(ok(o))
    }

    private fun examJson(e: Exam, t: Long) = JSONObject().put("id", e.id).put("name", e.name).put("date", day(e.date))
        .put("days_left", Analysis.daysLeft(e, t)).put("subjects", JSONArray(e.subjects)).put("subjects_missing", e.subjects.isEmpty())

    private fun listExams(a: JSONObject): ToolOutcome {
        val t = now()
        val all = repo.exams.sortedBy { it.date }
        val l = if (bool(a, "include_past") == true) all else all.filter { Analysis.daysLeft(it, t) >= 0 }
        return ToolOutcome(ok(JSONObject().put("exams", JSONArray(l.map { examJson(it, t) }))))
    }

    // ——————————————— 新建 ———————————————

    private suspend fun create(a: JSONObject): ToolOutcome {
        val subjName = str(a, "subject").orEmpty()
        val subj = if (subjName.isEmpty()) null else findSubject(repo.subjects, subjName)
        val draft = Draft(
            subject = subj?.name ?: subjName, subjectId = subj?.id ?: "",
            text = str(a, "text").orEmpty(), wrongAnswer = str(a, "wrong_answer").orEmpty(), correctAnswer = str(a, "correct_answer").orEmpty(),
            note = str(a, "note").orEmpty(), tags = joinList(strList(a, "tags").orEmpty()), knowledge = joinList(strList(a, "knowledge").orEmpty()),
            errorCause = joinList(strList(a, "error_causes").orEmpty()),
        )
        val freeId = ctx.chatId.takeIf { FreeChat.isFree(it) }
        if (freeId != null && bool(a, "from_conversation") != false) {
            val snap = repo.freeChat(freeId) ?: return ToolOutcome(err("这串随手问已经不在了"))
            val q = repo.saveFreeAsQuestion(freeId, draft)
            ctx.chatId = q.id // 对话已挪进新题，后面的回答也记在那里
            host.navigate(AgentNav.Question(q.id, chat = true))
            val undo: suspend () -> Unit = { repo.undoSaveFree(snap, q.id); host.navigate(AgentNav.FreeChat(freeId)) }
            return ToolOutcome(ok(JSONObject().put("no", q.serial).put("subject", q.subject).put("ref", q.ref).put("id", q.id).put("message", "已存成错题，对话和照片一起带过去了")),
                ActionLine("已存成错题 No. ${q.serial} · ${q.subject}", undo))
        }
        if (draft.text.isBlank()) return ToolOutcome(err("题目文字不能为空"))
        val q = repo.save(draft, autoClassify = draft.subject.isBlank())
        val undo: suspend () -> Unit = { repo.delete(q.id) }
        return ToolOutcome(ok(JSONObject().put("no", q.serial).put("subject", q.subject).put("ref", q.ref).put("id", q.id)), ActionLine("已记成新错题 No. ${q.serial} · ${q.subject}", undo))
    }

    // ——————————————— 修改 ———————————————

    /** 科目名 → 科目（没有就新建）；返回（科目，是否新建）。 */
    private fun subjectFor(name: String): Pair<Subject, Boolean>? {
        if (Subjects.norm(name).isEmpty()) return null
        findSubject(repo.subjects, name)?.let { return it to false }
        return repo.ensureSubject(name) to true
    }

    private suspend fun update(a: JSONObject): ToolOutcome {
        val q = one(a) ?: return notFound()
        val changed = mutableListOf<String>()
        var created: String? = null
        val subj = str(a, "subject")?.takeIf { it.isNotEmpty() }?.let { n -> subjectFor(n)?.also { if (it.second) created = it.first.name }?.first }
        val f: (Question) -> Question = { cur ->
            var n = cur
            str(a, "text")?.let { n = n.copy(text = it) }
            str(a, "wrong_answer")?.let { n = n.copy(wrongAnswer = it) }
            str(a, "correct_answer")?.let { n = n.copy(correctAnswer = it) }
            str(a, "note")?.let { n = n.copy(note = it) }
            str(a, "append_note")?.takeIf { it.isNotEmpty() }?.let { add -> n = n.copy(note = if (n.note.isBlank()) add else n.note + "\n\n" + add) }
            strList(a, "tags")?.let { n = n.copy(tags = joinList(it)) }
            strList(a, "add_tags")?.let { n = n.copy(tags = joinList(n.tagList + it)) }
            strList(a, "knowledge")?.let { n = n.copy(knowledge = joinList(it)) }
            strList(a, "add_knowledge")?.let { n = n.copy(knowledge = joinList(n.knowledgeList + it)) }
            strList(a, "error_causes")?.let { l -> n = n.copy(errorCause = joinList(l.filter { it in ErrorCause.all })) }
            if (subj != null) n = n.copy(subjectId = subj.id, subject = subj.name)
            n
        }
        val preview = f(q)
        if (preview.text != q.text) changed += "题目"
        if (preview.wrongAnswer != q.wrongAnswer) changed += "错解"
        if (preview.correctAnswer != q.correctAnswer) changed += "答案"
        if (preview.note != q.note) changed += "笔记"
        if (preview.tags != q.tags) changed += "标签"
        if (preview.knowledge != q.knowledge) changed += "知识点"
        if (preview.errorCause != q.errorCause) changed += "错因"
        if (preview.subjectId != q.subjectId) changed += "科目→${preview.subject}"
        if (changed.isEmpty()) return ToolOutcome(err("没有要改的内容（或和原来一样）"))
        val old = repo.editQuestion(q.id, f) ?: return ToolOutcome(err("找不到这道题"))
        val undo: suspend () -> Unit = { repo.restoreQuestion(old) }
        // 换了科目会拿到新科目的下一个号：返回改后的编号
        val now = repo.dao.get(q.id) ?: q
        val o = JSONObject().put("no", now.serial).put("subject", now.subject).put("ref", now.ref).put("changed", JSONArray(changed))
        created?.let { o.put("new_subject", it) }
        return ToolOutcome(ok(o), ActionLine("已修改 ${q.ref}：${changed.joinToString("、")}" + if (now.subjectId != q.subjectId) "（现为 ${now.ref}）" else "", undo))
    }

    private suspend fun gateBulk(qs: List<Question>, what: String): Boolean =
        qs.size <= BULK_CONFIRM_OVER || host.confirm("$what ${qs.size} 道题？", nosText(qs), "确定")

    private suspend fun setMastered(a: JSONObject): ToolOutcome {
        val on = bool(a, "mastered") ?: return ToolOutcome(err("缺少 mastered"))
        val (qs0, missing) = many(a)
        val qs = qs0.filter { it.archived != on }
        if (qs.isEmpty()) return ToolOutcome(err(if (qs0.isEmpty()) "找不到这些题" else if (on) "这些题已经是已掌握" else "这些题本来就在学习中"))
        val what = if (on) "标为已掌握" else "取消已掌握"
        if (!gateBulk(qs, what)) return ToolOutcome(cancelled())
        val olds = qs.mapNotNull { q -> repo.editQuestion(q.id) { it.copy(archived = on, correctStreak = if (on) it.correctStreak else 0) } }
        val undo: suspend () -> Unit = { olds.forEach { o -> repo.editQuestion(o.id) { it.copy(archived = o.archived, correctStreak = o.correctStreak) } } }
        return ToolOutcome(ok(missingNote(JSONObject().put("count", olds.size), missing)), ActionLine("已$what · ${nosText(qs)}", undo))
    }

    private suspend fun bulkEdit(a: JSONObject): ToolOutcome {
        val (qs, missing) = many(a)
        if (qs.isEmpty()) return ToolOutcome(err("找不到这些题"))
        val subj = str(a, "subject")?.takeIf { it.isNotEmpty() }?.let { subjectFor(it)?.first }
        val addT = strList(a, "add_tags").orEmpty(); val rmT = strList(a, "remove_tags").orEmpty().toSet()
        val addK = strList(a, "add_knowledge").orEmpty(); val rmK = strList(a, "remove_knowledge").orEmpty().toSet()
        val addC = strList(a, "add_error_causes").orEmpty().filter { it in ErrorCause.all }; val rmC = strList(a, "remove_error_causes").orEmpty().toSet()
        if (subj == null && addT.isEmpty() && rmT.isEmpty() && addK.isEmpty() && rmK.isEmpty() && addC.isEmpty() && rmC.isEmpty()) return ToolOutcome(err("没有要改的内容"))
        if (!gateBulk(qs, "批量修改")) return ToolOutcome(cancelled())
        val f: (Question) -> Question = { cur ->
            var n = cur.copy(
                tags = joinList((cur.tagList + addT).filter { it !in rmT }),
                knowledge = joinList((cur.knowledgeList + addK).filter { it !in rmK }),
                errorCause = joinList((cur.causeList + addC).filter { it !in rmC }),
            )
            if (subj != null) n = n.copy(subjectId = subj.id, subject = subj.name)
            n
        }
        val olds = qs.mapNotNull { repo.editQuestion(it.id, f) }
        val undo: suspend () -> Unit = { olds.forEach { repo.restoreQuestion(it) } }
        val parts = listOfNotNull(subj?.let { "科目→${it.name}" }, if (addT.isNotEmpty() || rmT.isNotEmpty()) "标签" else null,
            if (addK.isNotEmpty() || rmK.isNotEmpty()) "知识点" else null, if (addC.isNotEmpty() || rmC.isNotEmpty()) "错因" else null)
        return ToolOutcome(ok(missingNote(JSONObject().put("count", olds.size), missing)), ActionLine("已批量修改 ${parts.joinToString("、")} · ${nosText(qs)}", undo))
    }

    private suspend fun deleteQuestions(a: JSONObject): ToolOutcome {
        val (qs, missing) = many(a)
        if (qs.isEmpty()) return ToolOutcome(err("找不到这些题"))
        val detail = qs.sortedWith(compareBy({ it.subject }, { it.serial })).take(6).joinToString("\n") { "${it.ref} · ${it.title.take(24)}" } + if (qs.size > 6) "\n…共 ${qs.size} 道" else ""
        if (!host.confirm("删除 ${qs.size} 道错题？", detail + "\n删除后 2 分钟内可以撤销。", "删除")) return ToolOutcome(cancelled())
        val undos = qs.map { repo.deleteWithUndo(it.id, DELETE_UNDO_MS) }
        val undo: suspend () -> Unit = { undos.forEach { it() } }
        return ToolOutcome(ok(missingNote(JSONObject().put("count", qs.size), missing)), ActionLine("已删除 ${nosText(qs)} · 2 分钟内可撤销", undo, DELETE_UNDO_MS))
    }

    // ——————————————— 复习 ———————————————

    private suspend fun startReview(a: JSONObject): ToolOutcome {
        val t = now()
        val active = repo.activeQuestions.first()
        val subj = str(a, "subject")?.takeIf { it.isNotEmpty() }
        val kp = str(a, "knowledge")?.takeIf { it.isNotEmpty() }
        val weak = bool(a, "weak") == true
        val lim = (if (a.has("limit")) a.optInt("limit", 20) else 20).coerceIn(1, LIST_MAX)
        val pool = filter(active, JSONObject().apply { subj?.let { put("subject", it) }; kp?.let { put("knowledge", it) } }, repo.subjects, t)
        val dueOnly = bool(a, "due_only") ?: (!weak && kp == null)
        val ids = when {
            weak -> {
                val logs = repo.dao.allLogs().groupBy { it.questionId }
                pool.sortedByDescending { Analysis.weakness(it, logs[it.id] ?: emptyList()) }
            }
            dueOnly -> pool.filter { it.due <= t }.sortedBy { it.due }
            else -> pool.sortedBy { it.due }
        }.take(lim).map { it.id }
        if (ids.isEmpty()) return ToolOutcome(err(if (dueOnly) "这个范围里现在没有到期要复习的题（可以 due_only=false 或 weak=true 再试）" else "这个范围里没有学习中的题"))
        val title = listOfNotNull(subj, kp, if (weak) "弱点" else null).joinToString(" · ").ifEmpty { "今日复习" }
        host.navigate(AgentNav.Review(ids, title))
        return ToolOutcome(ok(JSONObject().put("count", ids.size).put("title", title)), ActionLine("已开始复习：$title · ${ids.size} 题"))
    }

    private suspend fun startQuiz(a: JSONObject): ToolOutcome {
        val q = one(a) ?: return notFound()
        return ToolOutcome(ok(JSONObject().put("question", brief(q, now()).put("text", q.text.take(1500)).put("correct_answer", q.correctAnswer.take(600)).put("correct_answer_is_ai_reference", q.aiAnswer).put("note", q.note.take(800)))
            .put("next", "出一道考查同一方法、情境不同的新题给学生（不要给答案），等他作答后判断对错、讲评，再调用 record_review 给 ${q.ref} 记录熟练度。")))
    }

    private suspend fun recordReview(a: JSONObject): ToolOutcome {
        val q = one(a) ?: return notFound()
        val r = ratingOf(str(a, "rating").orEmpty()) ?: return ToolOutcome(err("rating 只能是 again / hard / good / easy"))
        val undo = repo.reviewWithUndo(q.id, r) ?: return ToolOutcome(err("找不到这道题"))
        val after = repo.dao.get(q.id)
        val next = after?.let { if (it.archived) "已自动归档" else "下次 ${day(it.due)}" } ?: ""
        return ToolOutcome(ok(JSONObject().put("no", q.serial).put("subject", q.subject).put("ref", q.ref).put("rating", ratingLabel(r)).put("next", next)),
            ActionLine("已记录复习：${q.ref} ${ratingLabel(r)} · $next", undo))
    }

    // ——————————————— 考试 ———————————————

    private fun findExam(a: JSONObject): Exam? {
        str(a, "id")?.takeIf { it.isNotEmpty() }?.let { id -> repo.exams.firstOrNull { it.id == id }?.let { return it } }
        val n = str(a, "name")?.takeIf { it.isNotEmpty() } ?: return null
        return repo.exams.firstOrNull { it.name == n } ?: repo.exams.firstOrNull { it.name.isNotBlank() && (it.name.contains(n) || n.contains(it.name)) }
    }

    private fun saveExam(a: JSONObject): ToolOutcome {
        val t = now()
        // 给了 id → 改那一场；只给名字 → 同名的那场；都对不上 → 新建
        val id = str(a, "id")?.takeIf { it.isNotEmpty() }
        val old: Exam? = if (id != null) (repo.exams.firstOrNull { it.id == id } ?: return ToolOutcome(err("找不到这场考试")))
            else str(a, "name")?.takeIf { it.isNotEmpty() }?.let { n -> repo.exams.firstOrNull { it.name == n } }
        val dateStr = str(a, "date")
        val date = parseDay(dateStr)
        if (dateStr != null && date == null) return ToolOutcome(err("日期格式要 yyyy-MM-dd"))
        val subjNames = strList(a, "subjects")?.map { n -> findSubject(repo.subjects, n)?.name ?: Subjects.norm(n) }?.filter { it.isNotEmpty() }
        val e = if (old != null) old.copy(name = str(a, "name")?.takeIf { it.isNotEmpty() } ?: old.name, date = date?.let { Analysis.startOfDay(it) } ?: old.date, subjects = subjNames?.takeIf { it.isNotEmpty() } ?: old.subjects)
        else {
            if (date == null) return ToolOutcome(err("新建考试需要日期 date（yyyy-MM-dd）"))
            if (subjNames.isNullOrEmpty()) return ToolOutcome(err("新建考试需要 subjects（考哪几科；每场考试只算这些科目的错题）"))
            Exam(UUID.randomUUID().toString(), str(a, "name").orEmpty().ifEmpty { "考试" }, Analysis.startOfDay(date), subjNames.orEmpty(), t)
        }
        repo.saveExam(e)
        val left = Analysis.daysLeft(e, t)
        val undo: suspend () -> Unit = { if (old != null) repo.saveExam(old) else repo.deleteExam(e.id) }
        val when_ = if (left > 0) "还有 $left 天" else if (left == 0) "就是今天" else "已过去 ${-left} 天"
        return ToolOutcome(ok(JSONObject().put("exam", examJson(e, t))), ActionLine("${if (old != null) "已修改" else "已添加"}考试：${e.name} · ${day(e.date)}（$when_）", undo))
    }

    private suspend fun deleteExam(a: JSONObject): ToolOutcome {
        val e = findExam(a) ?: return ToolOutcome(err("找不到这场考试"))
        if (!host.confirm("删除考试「${e.name}」？", "${day(e.date)} · ${if (e.subjects.isEmpty()) "全部科目" else e.subjects.joinToString("、")}", "删除")) return ToolOutcome(cancelled())
        repo.deleteExam(e.id)
        val undo: suspend () -> Unit = { repo.saveExam(e) }
        return ToolOutcome(ok(), ActionLine("已删除考试：${e.name}", undo))
    }

    // ——————————————— 科目 ———————————————

    private suspend fun addSubject(a: JSONObject): ToolOutcome {
        val name = str(a, "name").orEmpty()
        val s = repo.addSubject(name) ?: return ToolOutcome(err(if (Subjects.norm(name).isEmpty()) "科目名不能为空" else "已经有「${Subjects.norm(name)}」这门科目了"))
        val undo: suspend () -> Unit = { if (repo.subjectCount(s.id) == 0) repo.deleteSubject(s.id) }
        return ToolOutcome(ok(JSONObject().put("name", s.name)), ActionLine("已新建科目「${s.name}」", undo))
    }

    private suspend fun renameSubject(a: JSONObject): ToolOutcome {
        val s = findSubject(repo.subjects, str(a, "name").orEmpty()) ?: return ToolOutcome(err("找不到这门科目"))
        val nn = str(a, "new_name").orEmpty()
        if (!repo.renameSubject(s.id, nn)) return ToolOutcome(err("改名失败：新名字为空或和别的科目重名"))
        val newName = repo.subjectById(s.id)?.name ?: nn
        val undo: suspend () -> Unit = { repo.renameSubject(s.id, s.name) }
        return ToolOutcome(ok(JSONObject().put("name", newName)), ActionLine("已把「${s.name}」改名为「$newName」", undo))
    }

    private fun moveSubject(a: JSONObject): ToolOutcome {
        val s = findSubject(repo.subjects, str(a, "name").orEmpty()) ?: return ToolOutcome(err("找不到这门科目"))
        val list = repo.subjects
        val from = list.indexOfFirst { it.id == s.id }
        val to = ((if (a.has("position")) a.optInt("position", from + 1) else from + 1) - 1).coerceIn(0, list.lastIndex)
        if (from == to) return ToolOutcome(err("「${s.name}」已经在第 ${to + 1} 位"))
        repo.moveSubject(s.id, to - from)
        val undo: suspend () -> Unit = {
            val cur = repo.subjects.indexOfFirst { it.id == s.id }
            if (cur >= 0) repo.moveSubject(s.id, from - cur)
        }
        return ToolOutcome(ok(JSONObject().put("order", JSONArray(repo.subjects.map { it.name }))), ActionLine("已把「${s.name}」挪到第 ${to + 1} 位", undo))
    }

    private suspend fun deleteSubject(a: JSONObject): ToolOutcome {
        val s = findSubject(repo.subjects, str(a, "name").orEmpty()) ?: return ToolOutcome(err("找不到这门科目"))
        val n = repo.subjectCount(s.id)
        val target = str(a, "move_to")?.takeIf { it.isNotEmpty() }?.let { findSubject(repo.subjects.filter { it.id != s.id }, it) }
        if (n > 0 && target == null) return ToolOutcome(err("「${s.name}」里有 $n 道题，需要 move_to 指定挪到哪一科"))
        val detail = if (n > 0) "里面的 $n 道题会挪到「${target!!.name}」。可以撤销。" else "这门科目里没有题。可以撤销。"
        if (!host.confirm("删除科目「${s.name}」？", detail, "删除")) return ToolOutcome(cancelled())
        val snap = repo.snapshotSubject(s.id) ?: return ToolOutcome(err("找不到这门科目"))
        if (!repo.deleteSubject(s.id, target?.id)) return ToolOutcome(err("没删成"))
        val undo: suspend () -> Unit = { repo.undoDeleteSubject(snap) }
        val moved = if (n > 0) " · $n 道题挪到「${target!!.name}」" else ""
        return ToolOutcome(ok(JSONObject().put("moved", n)), ActionLine("已删除科目「${s.name}」$moved", undo))
    }

    // ——————————————— 导出与同步 ———————————————

    private suspend fun exportPdf(a: JSONObject): ToolOutcome {
        val qs = if (a.has("nos")) many(a, fallbackToCurrent = false).first else filter(visible(), a, repo.subjects, now())
        if (qs.isEmpty()) return ToolOutcome(err("没有符合条件的题"))
        host.navigate(AgentNav.Export(qs.map { it.id }))
        return ToolOutcome(ok(JSONObject().put("count", qs.size).put("message", "导出页已打开，学生点「导出」选保存位置即可")),
            ActionLine("已打开导出页 · 选好 ${qs.size} 题，点「导出」选保存位置"))
    }

    private suspend fun sendToNotebook(a: JSONObject): ToolOutcome {
        val p = repo.prefs
        if (!p.notebookEnabled) return ToolOutcome(err("笔记本功能没开：请学生到「我的 › 笔记本」里打开"))
        if (!p.notebookAuthorized) return ToolOutcome(err("笔记本还没授权：请学生到「我的 › 笔记本」里授权"))
        val subj = str(a, "subject")?.takeIf { it.isNotEmpty() }
        val qs = when {
            a.has("nos") -> many(a, fallbackToCurrent = false).first
            subj != null -> filter(visible(), JSONObject().put("subject", subj), repo.subjects, now())
            else -> many(a).first
        }
        if (qs.isEmpty()) return ToolOutcome(err("没有符合条件的题"))
        val already = qs.filter { it.notebookSource != null && !it.notebookPending }
        val todo = qs.filter { it !in already }
        if (todo.isEmpty()) return ToolOutcome(ok(JSONObject().put("uploaded", 0).put("message", "这些题都已经在笔记本里了")))
        // 和「问助手」一样：排进队列，再按科目上传（上传逻辑本身不动）
        for (q in todo) if (!q.notebookPending) repo.dao.setNotebookState(q.id, true, q.notebookSource)
        val sids = todo.map { q -> q.subjectId.ifEmpty { repo.ensureSubject(q.subject).id } }.distinct()
        for (sid in sids) repo.flushNotebook(sid)
        val done = todo.count { q -> repo.dao.get(q.id)?.let { !it.notebookPending && it.notebookSource != null } == true }
        val error = p.notebookError
        if (done == 0) return ToolOutcome(err("没传上去：" + error.ifEmpty { "未知原因" } + "（已排队，之后会自动重试）"))
        return ToolOutcome(ok(JSONObject().put("uploaded", done).put("already_there", already.size).apply { if (error.isNotEmpty()) put("warning", error) }),
            ActionLine("已传到笔记本 · $done 题" + if (done < todo.size) "（${todo.size - done} 题排队重试）" else ""))
    }

    private fun syncNow(): ToolOutcome {
        if (!repo.prefs.syncReady) return ToolOutcome(err("还没设置同步（要学生自己在「我的 › 同步」里选同步位置、登录）；也可以打开「备份与恢复」导出 JSON 备份"))
        repo.requestSync()
        return ToolOutcome(ok(JSONObject().put("message", "已开始同步，后台进行")), ActionLine("已开始同步"))
    }

    private suspend fun restoreBackup(): ToolOutcome {
        if (!host.confirm("从备份文件恢复？", "接下来选一个错题本 JSON 备份文件。按修改时间合并：备份里更新的题会覆盖本机的。恢复后可以撤销。", "选文件")) return ToolOutcome(cancelled())
        val bytes = host.pickBackupFile() ?: return ToolOutcome(JSONObject().put("ok", false).put("cancelled", true).put("message", "没选文件").toString())
        val snap = repo.snapshotAll()
        val (n, skip) = runCatching { repo.importJson(bytes) }.getOrElse { return ToolOutcome(err("恢复失败：" + (it.message ?: "文件不对").take(80))) }
        val undo: suspend () -> Unit = { repo.undoRestore(snap) }
        val skipped = if (skip > 0) "，跳过 $skip 条" else ""
        return ToolOutcome(ok(JSONObject().put("imported", n).put("skipped", skip)), ActionLine("已从备份恢复 · 新增或更新 $n 条$skipped", undo))
    }

    // ——————————————— 跳转 ———————————————

    private suspend fun openPage(a: JSONObject): ToolOutcome {
        val page = str(a, "page").orEmpty()
        val (nav, label) = when (page) {
            "question" -> {
                val q = one(a) ?: return notFound()
                AgentNav.Question(q.id) to q.ref
            }
            "notebook" -> {
                val n = str(a, "subject").orEmpty()
                val s = findSubject(repo.subjects, n)
                val key = when {
                    s != null -> if (s.name == Shelf.OTHER) Shelf.UNSORTED else s.name
                    n == Shelf.UNSORTED -> Shelf.UNSORTED
                    else -> return ToolOutcome(err("找不到这门科目"))
                }
                AgentNav.Book(key) to "「$key」错题本"
            }
            "settings" -> AgentNav.Page("me") to "「我的」"
            "notebook_settings" -> AgentNav.Page("notebook") to "笔记本设置"
            "backup" -> AgentNav.Page("backup") to "备份与恢复"
            "sync_settings" -> AgentNav.Page("sync") to "同步设置"
            "subjects" -> AgentNav.Page("subjects") to "科目管理"
            "exams" -> AgentNav.Page("exams") to "考前冲刺"
            "review" -> AgentNav.Page("review") to "复习页"
            "stats" -> AgentNav.Page("stats") to "统计页"
            else -> return ToolOutcome(err("没有这个页面"))
        }
        host.navigate(nav)
        return ToolOutcome(ok(), ActionLine("已打开$label"))
    }
}
