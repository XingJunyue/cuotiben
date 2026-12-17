package app.cuotiben.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 题目上的一张图。[key] 是本地/云端文件名的主体（旧版单图 = 题目 id；新图 = 题目 id + "_" + 随机后缀），
 * [group] 为 [Q] 题干 / [MINE] 我的解法 / [ANS] 标准解答。
 */
data class QImage(val key: String, val group: String, val driveId: String? = null, val uploaded: Boolean = false) {
    companion object {
        const val Q = "q"; const val MINE = "mine"; const val ANS = "ans"
        val groups = listOf(Q, MINE, ANS)
        fun label(g: String) = when (g) { MINE -> "我的解法"; ANS -> "标准解答"; else -> "题干" }

        fun encode(l: List<QImage>): String = JSONArray().apply {
            l.forEach { put(JSONObject().put("k", it.key).put("g", it.group).put("d", it.driveId ?: JSONObject.NULL).put("u", it.uploaded)) }
        }.toString()

        fun decode(s: String): List<QImage> = runCatching {
            val a = JSONArray(s)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                QImage(o.getString("k"), o.optString("g", Q).ifEmpty { Q }, if (o.isNull("d")) null else o.optString("d").ifEmpty { null }, o.optBoolean("u"))
            }
        }.getOrDefault(emptyList())
    }
}

/** 错因：录题和详情页一行芯片；进入弱点分析。 */
object ErrorCause {
    val all = listOf("概念不清", "计算失误", "审题错误", "方法不会", "粗心", "其他")
    fun toggle(current: String, c: String): String {
        val l = splitList(current)
        return joinList(if (c in l) l - c else l + c)
    }
}

/** 一场考试。[subjects] 为科目名（空 = 全部科目）；[date] = 考试当天 00:00；[start] = 加入时间（「考前过一遍」从这时算起）。 */
data class Exam(val id: String, val name: String, val date: Long, val subjects: List<String>, val start: Long) {
    companion object {
        fun encode(l: List<Exam>): String = JSONArray().apply {
            l.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("date", it.date).put("subjects", JSONArray(it.subjects)).put("start", it.start)) }
        }.toString()

        fun decode(s: String): List<Exam> = runCatching {
            val a = JSONArray(s)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val subs = o.optJSONArray("subjects") ?: JSONArray()
                Exam(o.getString("id"), o.optString("name"), o.optLong("date"), (0 until subs.length()).map { subs.optString(it) }.filter { it.isNotBlank() }, o.optLong("start"))
            }
        }.getOrDefault(emptyList())
    }
}

/** 错题列表的搜索与筛选（纯函数，便于测试）。 */
data class QFilter(
    val query: String = "",
    val subject: String? = null,
    val tags: Set<String> = emptySet(),
    val causes: Set<String> = emptySet(),
    /** 记录日期：0 全部 / 7 近 7 天 / 30 近 30 天 / -30 30 天以前 */
    val days: Int = 0,
    /** 掌握状态：0 学习中（默认）/ 1 已归档 / 2 全部 */
    val status: Int = 0,
) {
    /** 除搜索词与科目外，筛选 sheet 里有几项生效。 */
    val sheetCount: Int get() = tags.size + causes.size + (if (days != 0) 1 else 0) + (if (status != 0) 1 else 0)

    fun apply(qs: List<Question>, now: Long): List<Question> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val day = 24L * 3600 * 1000
        return qs.filter { q ->
            (when (status) { 0 -> !q.archived; 1 -> q.archived; else -> true }) &&
                (subject == null || q.subject == subject) &&
                (tags.isEmpty() || q.tagList.any { it in tags }) &&
                (causes.isEmpty() || q.causeList.any { it in causes }) &&
                (when {
                    days > 0 -> q.createdAt >= now - days * day
                    days < 0 -> q.createdAt < now + days * day
                    else -> true
                }) &&
                (words.isEmpty() || run {
                    val hay = listOf(q.text, q.wrongAnswer, q.correctAnswer, q.note, q.tags, q.knowledge, q.subject, q.errorCause, "no.${q.serial}", "no. ${q.serial}")
                        .joinToString("\n").lowercase()
                    words.all { hay.contains(it) }
                })
        }
    }
}
