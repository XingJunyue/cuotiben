package app.cuotiben.data

import app.cuotiben.fsrs.Fsrs
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.min

enum class Dim(val label: String) { Subject("学科"), Tag("标签"), Knowledge("知识点") }

data class Weak(
    val key: String, val count: Int, val errorRate: Float, val avgLapses: Float,
    val avgDifficulty: Float, val score: Float, val ids: List<String>,
)

object Analysis {
    fun startOfDay(t: Long): Long = Calendar.getInstance().apply {
        timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** 单题弱点分 0..1：错误率（入本即算一次错）50% + FSRS 难度 30% + 遗忘次数 20%。 */
    fun weakness(q: Question, logs: List<ReviewLog>): Float {
        val again = logs.count { it.rating == 1 }; val hard = logs.count { it.rating == 2 }
        val err = (1f + again + 0.5f * hard) / (1f + logs.size)
        val d = if (q.reps > 0) q.difficulty.toFloat() else 5.5f
        return 0.5f * err + 0.3f * ((d - 1f) / 9f) + 0.2f * min(1f, q.lapses / 3f)
    }

    fun groups(qs: List<Question>, logs: Map<String, List<ReviewLog>>, dim: Dim): List<Weak> {
        val buckets = HashMap<String, MutableList<Question>>()
        for (q in qs) {
            val keys = when (dim) { Dim.Subject -> listOf(q.subject); Dim.Tag -> q.tagList; Dim.Knowledge -> q.knowledgeList }
            keys.forEach { buckets.getOrPut(it) { mutableListOf() } += q }
        }
        return buckets.map { (k, list) ->
            var again = 0f; var total = 0
            var lapses = 0f; var dSum = 0f; var score = 0f
            for (q in list) {
                val l = logs[q.id] ?: emptyList()
                again += 1f + l.count { it.rating == 1 } + 0.5f * l.count { it.rating == 2 }
                total += 1 + l.size
                lapses += q.lapses
                dSum += if (q.reps > 0) q.difficulty.toFloat() else 5.5f
                score += weakness(q, l)
            }
            val n = list.size
            Weak(k, n, again / total, lapses / n, dSum / n, score / n, list.sortedByDescending { weakness(it, logs[it.id] ?: emptyList()) }.map { it.id })
        }.sortedWith(compareByDescending<Weak> { it.score }.thenByDescending { it.count })
    }

    data class Today(val dueToday: Int, val dueNow: Int, val reviewedToday: Int, val retention: Int?, val streak: Int, val addedThisWeek: Int)

    fun today(qs: List<Question>, logs: List<ReviewLog>, now: Long): Today {
        val sod = startOfDay(now); val eod = sod + Fsrs.DAY
        val recent = logs.filter { it.at >= now - 30 * Fsrs.DAY }
        val retention = if (recent.isEmpty()) null else (recent.count { it.rating > 1 } * 100 / recent.size)
        val days = logs.map { startOfDay(it.at) }.toHashSet()
        var streak = 0; var d = if (sod in days) sod else sod - Fsrs.DAY
        while (d in days) { streak++; d = startOfDay(d - Fsrs.DAY / 2) }
        return Today(
            dueToday = qs.count { it.due < eod }, dueNow = qs.count { it.due <= now },
            reviewedToday = logs.count { it.at >= sod }, retention = retention, streak = streak,
            addedThisWeek = qs.count { it.createdAt >= sod - 6 * Fsrs.DAY },
        )
    }

    data class ExamPlan(
        val daysLeft: Int, val target: Int, val done: Int, val queue: List<Question>,
        val unseen: Int, val pool: Int, val passed: Boolean,
    )

    /**
     * 考前模式：考试前每道题（所选学科）至少过一遍。今天的新题配额 = ⌈考前尚未复习过的题 ÷ 剩余天数⌉，
     * 按弱点分从高到低先排；再加上已到期的题。
     */
    fun examPlan(p: Prefs, qs: List<Question>, logs: List<ReviewLog>, now: Long): ExamPlan? {
        if (!p.examEnabled || p.examDate == 0L) return null
        val subs = p.examSubjects
        val pool = qs.filter { subs.isEmpty() || it.subject in subs }
        val byQ = logs.groupBy { it.questionId }
        val sod = startOfDay(now)
        val passed = p.examDate < sod
        val daysLeft = if (passed) 0 else ((p.examDate - sod + Fsrs.DAY - 1) / Fsrs.DAY).toInt().coerceAtLeast(1)
        val ids = pool.map { it.id }.toHashSet()
        val seenBefore = logs.filter { it.at >= p.examStart && it.at < sod && it.questionId in ids }.map { it.questionId }.toHashSet()
        val doneToday = logs.filter { it.at >= sod && it.questionId in ids }.map { it.questionId }.toHashSet()
        val unseenBefore = pool.filter { it.id !in seenBefore }
        val quota = if (daysLeft == 0) 0 else ceil(unseenBefore.size / daysLeft.toDouble()).toInt()
        val doneNew = unseenBefore.count { it.id in doneToday }
        val w = { q: Question -> weakness(q, byQ[q.id] ?: emptyList()) }
        val remainingNew = unseenBefore.filter { it.id !in doneToday }.sortedByDescending(w).take((quota - doneNew).coerceAtLeast(0))
        val newIds = remainingNew.map { it.id }.toHashSet()
        val dueNow = pool.filter { it.due <= now && it.id !in newIds && (it.id !in doneToday || it.due <= now) }.sortedByDescending(w)
        val queue = (dueNow + remainingNew).distinctBy { it.id }
        val unseenAll = pool.count { it.id !in seenBefore && it.id !in doneToday }
        return ExamPlan(daysLeft, doneToday.size + queue.size, doneToday.size, queue, unseenAll, pool.size, passed)
    }
}
