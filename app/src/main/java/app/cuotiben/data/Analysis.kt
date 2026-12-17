package app.cuotiben.data

import app.cuotiben.fsrs.Fsrs
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.min

enum class Dim(val label: String) { Subject("学科"), Cause("错因"), Tag("标签"), Knowledge("知识点") }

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
            val keys = when (dim) { Dim.Subject -> listOf(q.subject); Dim.Cause -> q.causeList; Dim.Tag -> q.tagList; Dim.Knowledge -> q.knowledgeList }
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
        /** 最近的一场（首页/小组件显示它）。 */
        val exam: Exam, val daysLeft: Int, val target: Int, val done: Int, val queue: List<Question>,
        val unseen: Int, val pool: Int, val passed: Boolean = false,
        /** 还没考的场数。 */
        val upcoming: Int = 1,
    )

    /** 距考试还有几天（考试当天 = 0；已过 = 负数）。 */
    fun daysLeft(e: Exam, now: Long): Int = Math.round((startOfDay(e.date) - startOfDay(now)) / Fsrs.DAY.toDouble()).toInt()

    fun upcomingExams(exams: List<Exam>, now: Long): List<Exam> = exams.filter { daysLeft(it, now) >= 0 }.sortedBy { it.date }

    /**
     * 考前模式（多场考试合并）：每场考试前，范围内每道题至少过一遍。每场的新题配额 = ⌈考前还没复习过的题 ÷ 剩余天数⌉，
     * 弱点分高的先来；再加上已到期的题。越近的考试排越前，同一道题只排一次。[qs] 应为未归档的题。
     */
    fun examPlan(exams: List<Exam>, qs: List<Question>, logs: List<ReviewLog>, now: Long): ExamPlan? {
        val upcoming = upcomingExams(exams, now)
        if (upcoming.isEmpty()) return null
        val sod = startOfDay(now)
        val byQ = logs.groupBy { it.questionId }
        val w = { q: Question -> weakness(q, byQ[q.id] ?: emptyList()) }
        val doneToday = logs.filter { it.at >= sod }.map { it.questionId }.toHashSet()
        val queue = LinkedHashMap<String, Question>()
        val union = HashMap<String, Question>()
        val unseenAll = HashSet<String>()
        for (e in upcoming) {
            val pool = qs.filter { e.subjects.isEmpty() || it.subject in e.subjects }
            pool.forEach { union[it.id] = it }
            val days = daysLeft(e, now).coerceAtLeast(1)
            val ids = pool.map { it.id }.toHashSet()
            val seenBefore = logs.filter { it.at >= e.start && it.at < sod && it.questionId in ids }.map { it.questionId }.toHashSet()
            val unseenBefore = pool.filter { it.id !in seenBefore }
            unseenBefore.filter { it.id !in doneToday }.forEach { unseenAll += it.id }
            val quota = ceil(unseenBefore.size / days.toDouble()).toInt()
            val doneNew = unseenBefore.count { it.id in doneToday }
            // 先这一场到期的题，再这一场今天的新题配额
            pool.filter { it.due <= now }.sortedByDescending(w).forEach { queue.putIfAbsent(it.id, it) }
            unseenBefore.filter { it.id !in doneToday && it.id !in queue }.sortedByDescending(w)
                .take((quota - doneNew).coerceAtLeast(0)).forEach { queue.putIfAbsent(it.id, it) }
        }
        val done = doneToday.count { it in union }
        val first = upcoming.first()
        return ExamPlan(first, daysLeft(first, now), done + queue.size, done, queue.values.toList(), unseenAll.size, union.size, false, upcoming.size)
    }
}
