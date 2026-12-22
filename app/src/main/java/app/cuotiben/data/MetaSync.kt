package app.cuotiben.data

import org.json.JSONArray
import org.json.JSONObject

/** 一门科目的同步记录。[order] = 在科目列表里的位置；[deletedAt] > 0 为墓碑。updatedAt = 0 表示 0.5.4 以前就有、还没改过。 */
data class SubjectRec(
    val id: String, val name: String, val order: Int,
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long = 0L,
) {
    val deleted: Boolean get() = deletedAt > 0L
}

/** 一场考试的同步记录（内容同 [Exam]）。 */
data class ExamRec(
    val id: String, val name: String, val date: Long, val subjects: List<String>, val start: Long,
    val updatedAt: Long, val deletedAt: Long = 0L,
) {
    val deleted: Boolean get() = deletedAt > 0L
    fun toExam() = Exam(id, name, date, subjects, start)
    fun sameContent(e: Exam) = e.id == id && e.name == name && e.date == date && e.subjects == subjects && e.start == start
}

/** 科目 + 考试的全部记录（含墓碑），记录按 id 排好，方便比较。 */
data class MetaDoc(val subjects: List<SubjectRec> = emptyList(), val exams: List<ExamRec> = emptyList()) {
    fun norm() = MetaDoc(subjects.sortedBy { it.id }, exams.sortedBy { it.id })
}

/**
 * 0.5.4：科目和考试跨设备同步（云端一个设置文件 [FILE]，各后端共用；备份文件里同样的两个数组）。
 *
 * - 每条带 updatedAt，删除留墓碑（deletedAt）。合并按 id，每条取 updatedAt 较新的（一样新时墓碑优先，再按内容定，保证各设备结果一致）。
 * - 合并后出现同名不同 id 的科目：留创建较早的那门（同时按 id），其余变墓碑，[Merge.remap] 告诉调用方把题挪过去。
 * - 本地改科目/考试时由 [stampSubjects] / [stampExams] 比对前后列表打时间戳。
 */
object MetaSync {
    const val FILE = "meta_subjects_exams.json"
    const val VERSION = 1

    // ———————— 编码 ————————

    fun subjectsJson(l: List<SubjectRec>): JSONArray = JSONArray().apply {
        l.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("order", it.order).put("createdAt", it.createdAt).put("updatedAt", it.updatedAt).put("deletedAt", it.deletedAt)) }
    }

    fun examsJson(l: List<ExamRec>): JSONArray = JSONArray().apply {
        l.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("date", it.date).put("subjects", JSONArray(it.subjects)).put("start", it.start).put("updatedAt", it.updatedAt).put("deletedAt", it.deletedAt)) }
    }

    fun toJson(d: MetaDoc): JSONObject = d.norm().let { n ->
        JSONObject().put("v", VERSION).put("subjects", subjectsJson(n.subjects)).put("exams", examsJson(n.exams))
    }

    /** 读 [o] 里的 "subjects" / "exams" 两个数组（云端设置文件和备份文件同一格式）。看不懂的条目跳过。 */
    fun fromJson(o: JSONObject): MetaDoc {
        val subs = ArrayList<SubjectRec>()
        o.optJSONArray("subjects")?.let { a ->
            for (i in 0 until a.length()) {
                val s = a.optJSONObject(i) ?: continue
                val id = s.optString("id"); val name = Subjects.norm(s.optString("name"))
                if (id.isEmpty() || subs.any { it.id == id }) continue
                val del = s.optLong("deletedAt")
                if (name.isEmpty() && del <= 0L) continue
                subs += SubjectRec(id, name, s.optInt("order", i), s.optLong("createdAt"), s.optLong("updatedAt"), del)
            }
        }
        val exams = ArrayList<ExamRec>()
        o.optJSONArray("exams")?.let { a ->
            for (i in 0 until a.length()) {
                val e = a.optJSONObject(i) ?: continue
                val id = e.optString("id")
                if (id.isEmpty() || exams.any { it.id == id }) continue
                val sa = e.optJSONArray("subjects") ?: JSONArray()
                exams += ExamRec(id, e.optString("name"), e.optLong("date"), (0 until sa.length()).map { sa.optString(it) }.filter { it.isNotBlank() },
                    e.optLong("start"), e.optLong("updatedAt"), e.optLong("deletedAt"))
            }
        }
        return MetaDoc(subs, exams).norm()
    }

    fun encode(d: MetaDoc): String = toJson(d).toString()
    fun decode(s: String): MetaDoc = if (s.isBlank()) MetaDoc() else runCatching { fromJson(JSONObject(s)) }.getOrDefault(MetaDoc())

    // ———————— 本地记录 ⇄ 列表 ————————

    /** 列表里有、记录里没有的（0.5.4 以前就有的）补一条 updatedAt = 0 的记录：别的设备改过的一律比它新。 */
    fun withLegacy(doc: MetaDoc, subjects: List<Subject>, exams: List<Exam>): MetaDoc {
        val sIds = doc.subjects.map { it.id }.toSet(); val eIds = doc.exams.map { it.id }.toSet()
        val addS = subjects.mapIndexedNotNull { i, s -> if (s.id in sIds) null else SubjectRec(s.id, s.name, i, 0L, 0L) }
        val addE = exams.filter { it.id !in eIds }.map { ExamRec(it.id, it.name, it.date, it.subjects, it.start, 0L) }
        return if (addS.isEmpty() && addE.isEmpty()) doc.norm() else MetaDoc(doc.subjects + addS, doc.exams + addE).norm()
    }

    /** 科目列表改成 [list]：新加的、改名的、挪了位置的打上 [now]；不在列表里的变墓碑。 */
    fun stampSubjects(doc: MetaDoc, list: List<Subject>, now: Long): MetaDoc {
        val by = LinkedHashMap<String, SubjectRec>(); doc.subjects.forEach { by[it.id] = it }
        list.forEachIndexed { i, s ->
            val r = by[s.id]
            by[s.id] = when {
                r == null -> SubjectRec(s.id, s.name, i, now, now)
                r.deleted || r.name != s.name || r.order != i -> r.copy(name = s.name, order = i, updatedAt = now, deletedAt = 0L)
                else -> r
            }
        }
        val ids = list.map { it.id }.toSet()
        for (r in doc.subjects) if (!r.deleted && r.id !in ids) by[r.id] = r.copy(updatedAt = now, deletedAt = now)
        return MetaDoc(by.values.toList(), doc.exams).norm()
    }

    /** 考试列表改成 [list]：新加的、内容变了的打上 [now]；不在列表里的变墓碑。 */
    fun stampExams(doc: MetaDoc, list: List<Exam>, now: Long): MetaDoc {
        val by = LinkedHashMap<String, ExamRec>(); doc.exams.forEach { by[it.id] = it }
        for (e in list) {
            val r = by[e.id]
            if (r == null || r.deleted || !r.sameContent(e)) by[e.id] = ExamRec(e.id, e.name, e.date, e.subjects, e.start, now)
        }
        val ids = list.map { it.id }.toSet()
        for (r in doc.exams) if (!r.deleted && r.id !in ids) by[r.id] = r.copy(updatedAt = now, deletedAt = now)
        return MetaDoc(doc.subjects, by.values.toList()).norm()
    }

    /** 记录 → 界面用的科目列表（按位置，同位置按创建时间、id）。 */
    fun liveSubjects(doc: MetaDoc): List<Subject> = doc.subjects.filter { !it.deleted }
        .sortedWith(compareBy<SubjectRec>({ it.order }, { it.createdAt }, { it.id })).map { Subject(it.id, it.name) }

    fun liveExams(doc: MetaDoc): List<Exam> = doc.exams.filter { !it.deleted }.sortedWith(compareBy<ExamRec>({ it.date }, { it.id })).map { it.toExam() }

    // ———————— 合并 ————————

    /** [doc] 合并结果；[remap] 被并掉的科目 id → 留下的 id；[localChanged] / [remoteChanged]：合并结果和本地 / 云端不一样。 */
    data class Merge(val doc: MetaDoc, val remap: Map<String, String>, val localChanged: Boolean, val remoteChanged: Boolean)

    private fun <T> newer(a: T?, b: T?, at: (T) -> Long, del: (T) -> Boolean, key: (T) -> String): T = when {
        a == null -> b!!
        b == null -> a
        at(a) != at(b) -> if (at(a) > at(b)) a else b
        del(a) != del(b) -> if (del(a)) a else b
        else -> if (key(a) >= key(b)) a else b
    }

    fun merge(local: MetaDoc, remote: MetaDoc, now: Long): Merge {
        val ls = local.subjects.associateBy { it.id }; val rs = remote.subjects.associateBy { it.id }
        val subs = (ls.keys + rs.keys).map { id ->
            val a = ls[id]; val b = rs[id]
            val w = newer(a, b, { it.updatedAt }, { it.deleted }, { subjectsJson(listOf(it)).toString() })
            // 创建时间取两边较早的（0 = 0.5.4 以前就有，算最早）
            if (a != null && b != null) w.copy(createdAt = minOf(a.createdAt, b.createdAt)) else w
        }.toMutableList()
        // 同名不同 id：留创建较早的（同时按 id），其余变墓碑，题目挪过去
        val remap = LinkedHashMap<String, String>()
        subs.filter { !it.deleted }.groupBy { Subjects.norm(it.name) }.values.filter { it.size > 1 }.forEach { g ->
            val keep = g.minWithOrNull(compareBy<SubjectRec>({ it.createdAt }, { it.id }))!!
            for (s in g) if (s.id != keep.id) {
                remap[s.id] = keep.id
                val i = subs.indexOfFirst { it.id == s.id }
                subs[i] = s.copy(updatedAt = maxOf(now, s.updatedAt + 1), deletedAt = maxOf(now, s.updatedAt + 1))
            }
        }
        val le = local.exams.associateBy { it.id }; val re = remote.exams.associateBy { it.id }
        val exams = (le.keys + re.keys).map { id -> newer(le[id], re[id], { it.updatedAt }, { it.deleted }, { examsJson(listOf(it)).toString() }) }
        val doc = MetaDoc(subs, exams).norm()
        return Merge(doc, remap, doc != local.norm(), doc != remote.norm())
    }
}
