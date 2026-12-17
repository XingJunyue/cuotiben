package app.cuotiben.data

import org.json.JSONArray
import org.json.JSONObject

/** 错题 ⇄ JSON（Drive 文件与备份文件共用同一格式）。 */
object Codec {
    const val VERSION = 1

    fun toJson(q: Question, logs: List<ReviewLog>): JSONObject = JSONObject()
        .put("v", VERSION).put("id", q.id).put("serial", q.serial).put("subject", q.subject).put("subjectId", q.subjectId)
        .put("text", q.text).put("hasImage", q.hasImage).put("imageDriveId", q.imageDriveId ?: JSONObject.NULL)
        .put("wrongAnswer", q.wrongAnswer).put("correctAnswer", q.correctAnswer).put("note", q.note)
        .put("tags", q.tags).put("knowledge", q.knowledge).put("assistant", q.assistant).put("similar", q.similar)
        .put("createdAt", q.createdAt).put("updatedAt", q.updatedAt).put("deleted", q.deleted)
        .put("nbSource", q.notebookSource ?: JSONObject.NULL)
        .put("fsrs", JSONObject().put("state", q.state).put("s", q.stability).put("d", q.difficulty)
            .put("due", q.due).put("last", q.lastReview).put("reps", q.reps).put("lapses", q.lapses))
        .put("log", JSONArray().apply { logs.forEach { put(JSONArray().put(it.at).put(it.rating).put(it.elapsedDays).put(it.intervalMs)) } })

    fun fromJson(o: JSONObject, existing: Question?): Pair<Question, List<ReviewLog>> {
        val id = o.getString("id")
        val f = o.optJSONObject("fsrs") ?: JSONObject()
        fun str(k: String) = if (o.isNull(k)) null else o.optString(k)
        val q = Question(
            id = id, serial = o.optInt("serial", existing?.serial ?: 0), subject = o.optString("subject", "其他"), subjectId = o.optString("subjectId", existing?.subjectId ?: ""),
            text = o.optString("text"), hasImage = o.optBoolean("hasImage"), imageDriveId = str("imageDriveId"),
            imageUploaded = str("imageDriveId") != null,
            wrongAnswer = o.optString("wrongAnswer"), correctAnswer = o.optString("correctAnswer"), note = o.optString("note"),
            tags = o.optString("tags"), knowledge = o.optString("knowledge"), assistant = o.optString("assistant"), similar = o.optString("similar"),
            createdAt = o.optLong("createdAt"), updatedAt = o.optLong("updatedAt"), deleted = o.optBoolean("deleted"),
            dirty = false, driveFileId = existing?.driveFileId,
            notebookPending = existing?.notebookPending ?: false, notebookSource = str("nbSource") ?: existing?.notebookSource,
            state = f.optInt("state"), stability = f.optDouble("s", 0.0), difficulty = f.optDouble("d", 0.0),
            due = f.optLong("due"), lastReview = f.optLong("last"), reps = f.optInt("reps"), lapses = f.optInt("lapses"),
        )
        val arr = o.optJSONArray("log") ?: JSONArray()
        val logs = (0 until arr.length()).map {
            val a = arr.getJSONArray(it)
            ReviewLog(questionId = id, at = a.getLong(0), rating = a.getInt(1), elapsedDays = a.optDouble(2, 0.0), intervalMs = a.optLong(3))
        }
        return q to logs
    }
}
