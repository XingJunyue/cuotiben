package app.cuotiben.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 「助手」栏里的随手问（还没记成错题的题）。消息仍存在 Room 的 `chat` 表里（questionId = [id]，以 [PREFIX] 开头，
 * 不对应任何题目）；题目文字、照片这点元数据放在设置里，不改数据库结构。
 *
 * 同步（0.3.2 起）：每串一个 Drive 文件 `f_<id>.json`（元数据 + 整串消息），照片 `fimg_<id>.jpg`，
 * 和题目一样放在 appDataFolder，按 [updatedAt] 后写为准合并。删除/「存成错题」留一条墓碑（[deleted]，
 * 存成错题时 [movedTo] = 新题 id），同步出去后别的手机也删掉这串。
 *
 * @param image 本机照片路径（没下载/没有照片时为 null）
 * @param imageDriveId 照片在 Drive 上的文件 id（null = 还没传）
 */
data class FreeChat(
    val id: String, val text: String, val image: String?, val at: Long,
    val updatedAt: Long = at, val dirty: Boolean = true, val deleted: Boolean = false,
    val driveFileId: String? = null, val imageDriveId: String? = null, val movedTo: String? = null,
) {
    val hasImage: Boolean get() = image != null || imageDriveId != null

    companion object {
        const val PREFIX = "free-"
        fun isFree(id: String) = id.startsWith(PREFIX)

        private fun JSONObject.strOrNull(k: String) = if (isNull(k)) null else optString(k).ifEmpty { null }

        fun encode(l: List<FreeChat>): String = JSONArray().apply {
            l.forEach {
                put(JSONObject().put("id", it.id).put("text", it.text).put("image", it.image ?: JSONObject.NULL).put("at", it.at)
                    .put("updatedAt", it.updatedAt).put("dirty", it.dirty).put("deleted", it.deleted)
                    .put("driveFileId", it.driveFileId ?: JSONObject.NULL).put("imageDriveId", it.imageDriveId ?: JSONObject.NULL)
                    .put("movedTo", it.movedTo ?: JSONObject.NULL))
            }
        }.toString()

        /** 0.3.1 存的只有 id/text/image/at：读出来当作「还没同步过」（dirty），下次同步传上去。 */
        fun decode(s: String): List<FreeChat> = runCatching {
            val a = JSONArray(s)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id"); if (!isFree(id)) return@mapNotNull null
                val at = o.optLong("at")
                FreeChat(id, o.optString("text"), o.strOrNull("image"), at,
                    updatedAt = o.optLong("updatedAt", at), dirty = o.optBoolean("dirty", true), deleted = o.optBoolean("deleted"),
                    driveFileId = o.strOrNull("driveFileId"), imageDriveId = o.strOrNull("imageDriveId"), movedTo = o.strOrNull("movedTo"))
            }
        }.getOrDefault(emptyList())

        /** Drive 文件 / 备份里的一串：元数据 + 消息（格式和题目文件里的 chat 一样）。不含本机路径。 */
        fun toJson(c: FreeChat, msgs: List<ChatMsg>): JSONObject = JSONObject()
            .put("kind", "free").put("v", 1).put("id", c.id).put("text", c.text)
            .put("createdAt", c.at).put("updatedAt", c.updatedAt).put("deleted", c.deleted)
            .put("movedTo", c.movedTo ?: JSONObject.NULL).put("imageDriveId", c.imageDriveId ?: JSONObject.NULL)
            .put("chat", JSONArray().apply { msgs.forEach { put(JSONObject().put("r", it.role).put("c", it.content).put("t", it.at).put("k", it.kind)) } })

        /** 读回 [toJson]；image（本机路径）为 null，由调用方下载照片后填上。 */
        fun fromJson(o: JSONObject): Pair<FreeChat, List<ChatMsg>> {
            val id = o.getString("id")
            val at = o.optLong("createdAt")
            val c = FreeChat(id, o.optString("text"), null, at, updatedAt = o.optLong("updatedAt", at), dirty = false,
                deleted = o.optBoolean("deleted"), imageDriveId = o.strOrNull("imageDriveId"), movedTo = o.strOrNull("movedTo"))
            val a = o.optJSONArray("chat") ?: JSONArray()
            val msgs = (0 until a.length()).map { i ->
                val m = a.getJSONObject(i)
                ChatMsg(questionId = id, role = m.optString("r", "user"), content = m.optString("c"), at = m.optLong("t"), kind = m.optString("k"))
            }
            return c to msgs
        }

        /** 列表里的标题：题目文字第一行 → 第一句提问 → 「拍照题」。 */
        fun title(c: FreeChat?, firstUser: String?): String {
            val t = c?.text?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
            return t ?: firstUser?.trim()?.lineSequence()?.firstOrNull()?.takeIf { it.isNotEmpty() && c?.hasImage != true }
                ?: if (c?.hasImage == true) "拍照题" else "随手问"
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
