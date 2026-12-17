package app.cuotiben.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 「助手」栏里的随手问（还没记成错题的题）。消息仍存在 Room 的 `chat` 表里（questionId = [id]，以 [PREFIX] 开头，
 * 不对应任何题目，不参与同步）；题目文字和照片路径这点元数据放在设置里，不改数据库结构。
 * 「存成错题」时消息整串挪到新题目名下，这条元数据删掉。
 */
data class FreeChat(val id: String, val text: String, val image: String?, val at: Long) {
    companion object {
        const val PREFIX = "free-"
        fun isFree(id: String) = id.startsWith(PREFIX)

        fun encode(l: List<FreeChat>): String = JSONArray().apply {
            l.forEach { put(JSONObject().put("id", it.id).put("text", it.text).put("image", it.image ?: JSONObject.NULL).put("at", it.at)) }
        }.toString()

        fun decode(s: String): List<FreeChat> = runCatching {
            val a = JSONArray(s)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id"); if (!isFree(id)) return@mapNotNull null
                FreeChat(id, o.optString("text"), if (o.isNull("image")) null else o.optString("image").ifEmpty { null }, o.optLong("at"))
            }
        }.getOrDefault(emptyList())

        /** 列表里的标题：题目文字第一行 → 第一句提问 → 「拍照题」。 */
        fun title(c: FreeChat?, firstUser: String?): String {
            val t = c?.text?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
            return t ?: firstUser?.trim()?.lineSequence()?.firstOrNull()?.takeIf { it.isNotEmpty() && c?.image == null }
                ?: if (c?.image != null) "拍照题" else "随手问"
        }

        /**
         * 从助手的回答里挑出「答案」那一行（如「答案：x = 2」「**最终答案**：…」），挑不出来返回空串。
         * 整段讲解另外放进笔记。
         */
        fun answerFrom(reply: String): String {
            val re = Regex("^[#>*\\s-]*(?:\\*\\*)?(?:最终答案|标准答案|答案|结论)(?:\\*\\*)?\\s*[:：]\\s*(.+)$")
            for (line in reply.lines()) {
                val m = re.find(line.trim()) ?: continue
                val v = m.groupValues[1].trim().trim('*').trim()
                if (v.isNotEmpty()) return v
            }
            return ""
        }
    }
}
