package app.cuotiben.data

import org.json.JSONArray
import org.json.JSONObject

/** 错题 ⇄ JSON（Drive 文件与备份文件共用同一格式）。v2（0.2.0）增加错因、归档、多图、助手对话；读 v1 兼容。 */
object Codec {
    const val VERSION = 2

    class Decoded(val q: Question, val logs: List<ReviewLog>, /** null = 文件里没有对话字段（旧版），不要动本地对话 */ val chat: List<ChatMsg>?)

    fun toJson(q: Question, logs: List<ReviewLog>, chat: List<ChatMsg> = emptyList()): JSONObject {
        val imgs = q.imageList
        val cover = q.coverImage
        return JSONObject()
            .put("v", VERSION).put("id", q.id).put("serial", q.serial).put("sno", q.serial).put("legacySerial", q.legacySerial).put("aiAnswer", q.aiAnswer).put("subject", q.subject).put("subjectId", q.subjectId)
            // 旧版客户端只认单图：写封面图
            .put("text", q.text).put("hasImage", imgs.isNotEmpty()).put("imageDriveId", cover?.driveId ?: JSONObject.NULL)
            .put("images", JSONArray().apply { imgs.forEach { put(JSONObject().put("k", it.key).put("g", it.group).put("d", it.driveId ?: JSONObject.NULL)) } })
            .put("wrongAnswer", q.wrongAnswer).put("correctAnswer", q.correctAnswer).put("note", q.note)
            .put("tags", q.tags).put("knowledge", q.knowledge).put("assistant", q.assistant).put("similar", q.similar)
            .put("errorCause", q.errorCause).put("archived", q.archived).put("streak", q.correctStreak)
            .put("createdAt", q.createdAt).put("updatedAt", q.updatedAt).put("deleted", q.deleted)
            .put("nbSource", q.notebookSource ?: JSONObject.NULL)
            .put("fsrs", JSONObject().put("state", q.state).put("s", q.stability).put("d", q.difficulty)
                .put("due", q.due).put("last", q.lastReview).put("reps", q.reps).put("lapses", q.lapses))
            .put("log", JSONArray().apply { logs.forEach { put(JSONArray().put(it.at).put(it.rating).put(it.elapsedDays).put(it.intervalMs)) } })
            .put("chat", JSONArray().apply { chat.forEach { put(JSONObject().put("r", it.role).put("c", it.content).put("t", it.at).put("k", it.kind)) } })
    }

    fun decode(o: JSONObject, existing: Question?): Decoded {
        val id = o.getString("id")
        val f = o.optJSONObject("fsrs") ?: JSONObject()
        fun str(k: String) = if (o.isNull(k)) null else o.optString(k)
        val imgArr = o.optJSONArray("images")
        val imgs = imgArr?.let { a ->
            (0 until a.length()).map { i ->
                val io = a.getJSONObject(i)
                val d = if (io.isNull("d")) null else io.optString("d").ifEmpty { null }
                QImage(io.getString("k"), io.optString("g", QImage.Q).ifEmpty { QImage.Q }, d, d != null)
            }
        }
        val sid = o.optString("subjectId", existing?.subjectId ?: "")
        // 0.5.3 起文件里带科目内序号 sno；旧文件的 serial 是全局编号：记成 legacySerial，序号沿用本机的（同一科时），否则留 0 等重排
        val hasNo = o.has("sno")
        val no = if (hasNo) o.optInt("sno") else existing?.takeIf { it.subjectId == sid }?.serial ?: 0
        val legacy = if (o.has("legacySerial")) o.optInt("legacySerial") else if (!hasNo) o.optInt("serial", existing?.legacySerial ?: 0) else existing?.legacySerial ?: 0
        val q = Question(
            id = id, serial = no, subject = o.optString("subject", "其他"), subjectId = sid,
            text = o.optString("text"), hasImage = imgs?.isNotEmpty() ?: o.optBoolean("hasImage"), imageDriveId = str("imageDriveId"),
            imageUploaded = str("imageDriveId") != null,
            wrongAnswer = o.optString("wrongAnswer"), correctAnswer = o.optString("correctAnswer"), note = o.optString("note"),
            tags = o.optString("tags"), knowledge = o.optString("knowledge"), assistant = o.optString("assistant"), similar = o.optString("similar"),
            createdAt = o.optLong("createdAt"), updatedAt = o.optLong("updatedAt"), deleted = o.optBoolean("deleted"),
            dirty = false, driveFileId = existing?.driveFileId,
            notebookPending = existing?.notebookPending ?: false, notebookSource = str("nbSource") ?: existing?.notebookSource,
            state = f.optInt("state"), stability = f.optDouble("s", 0.0), difficulty = f.optDouble("d", 0.0),
            due = f.optLong("due"), lastReview = f.optLong("last"), reps = f.optInt("reps"), lapses = f.optInt("lapses"),
            errorCause = o.optString("errorCause"), archived = o.optBoolean("archived"), correctStreak = o.optInt("streak"),
            images = if (imgs == null) "" else QImage.encode(imgs),
            legacySerial = legacy, aiAnswer = o.optBoolean("aiAnswer"),
        )
        val arr = o.optJSONArray("log") ?: JSONArray()
        val logs = (0 until arr.length()).map {
            val a = arr.getJSONArray(it)
            ReviewLog(questionId = id, at = a.getLong(0), rating = a.getInt(1), elapsedDays = a.optDouble(2, 0.0), intervalMs = a.optLong(3))
        }
        val chat = o.optJSONArray("chat")?.let { a ->
            (0 until a.length()).map { i ->
                val m = a.getJSONObject(i)
                ChatMsg(questionId = id, role = m.optString("r", "user"), content = m.optString("c"), at = m.optLong("t"), kind = m.optString("k"))
            }
        }
        return Decoded(q, logs, chat)
    }

    fun fromJson(o: JSONObject, existing: Question?): Pair<Question, List<ReviewLog>> = decode(o, existing).let { it.q to it.logs }
}
