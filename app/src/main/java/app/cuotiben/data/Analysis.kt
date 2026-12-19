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
        /** 这场考试（合并计划里是最近的一场）。 */
        val exam: Exam, val daysLeft: Int, val target: Int, val done: Int, val queue: List<Question>,
        /** 考前还没过的题（不含今天已过的），和今日配额同一个口径。 */
        val unseen: Int, val pool: Int, val passed: Boolean = false,
        /** 还没考的场数。 */
        val upcoming: Int = 1,
    )

    /** 距考试还有几天（考试当天 = 0；已过 = 负数）。 */
    fun daysLeft(e: Exam, now: Long): Int = Math.round((startOfDay(e.date) - startOfDay(now)) / Fsrs.DAY.toDouble()).toInt()

    fun upcomingExams(exams: List<Exam>, now: Long): List<Exam> = exams.filter { daysLeft(it, now) >= 0 }.sortedBy { it.date }

    /** 这场考试的范围：只算它选的科目（没选科目 = 没有题，界面会让用户去选）。 */
    fun examPool(e: Exam, qs: List<Question>): List<Question> = if (e.subjects.isEmpty()) emptyList() else qs.filter { it.subject in e.subjects }

    /**
     * 单场考试的今日计划（只看这场的科目）：考前范围内每道题至少过一遍，新题配额 = ⌈考前还没复习过的题 ÷ 剩余天数⌉，
     * 弱点分高的先来；再加上本场范围内已到期的题。[qs] 应为未归档的题。
     */
    fun planFor(e: Exam, qs: List<Question>, logs: List<ReviewLog>, now: Long, upcoming: Int = 1): ExamPlan {
        val sod = startOfDay(now)
        val pool = examPool(e, qs)
        val ids = pool.map { it.id }.toHashSet()
        val byQ = logs.groupBy { it.questionId }
        val w = { q: Question -> weakness(q, byQ[q.id] ?: emptyList()) }
        val doneToday = logs.filter { it.at >= sod && it.questionId in ids }.map { it.questionId }.toHashSet()
        val days = daysLeft(e, now).coerceAtLeast(1)
        val seenBefore = logs.filter { it.at >= e.start && it.at < sod && it.questionId in ids }.map { it.questionId }.toHashSet()
        val unseenBefore = pool.filter { it.id !in seenBefore }
        val quota = ceil(unseenBefore.size / days.toDouble()).toInt()
        val doneNew = unseenBefore.count { it.id in doneToday }
        val queue = LinkedHashMap<String, Question>()
        // 先本场到期的题，再本场今天的新题配额
        pool.filter { it.due <= now && it.id !in doneToday }.sortedByDescending(w).forEach { queue.putIfAbsent(it.id, it) }
        unseenBefore.filter { it.id !in doneToday && it.id !in queue }.sortedByDescending(w)
            .take((quota - doneNew).coerceAtLeast(0)).forEach { queue.putIfAbsent(it.id, it) }
        val left = unseenBefore.count { it.id !in doneToday }
        return ExamPlan(e, daysLeft(e, now), doneToday.size + queue.size, doneToday.size, queue.values.toList(), left, pool.size, false, upcoming)
    }

    /** 每场还没考的考试各一份计划（越近越前），首页堆叠卡片一张一场。 */
    fun examPlans(exams: List<Exam>, qs: List<Question>, logs: List<ReviewLog>, now: Long): List<ExamPlan> {
        val up = upcomingExams(exams, now)
        return up.map { planFor(it, qs, logs, now, up.size) }
    }

    /**
     * 考前模式（多场合并，给「开始今天的冲刺」/提醒用）：每场只按自己的科目排，越近的考试排越前，同一道题只排一次。
     * [exam] / [ExamPlan.daysLeft] 是最近的一场。
     */
    fun examPlan(exams: List<Exam>, qs: List<Question>, logs: List<ReviewLog>, now: Long): ExamPlan? {
        val plans = examPlans(exams, qs, logs, now)
        if (plans.isEmpty()) return null
        val queue = LinkedHashMap<String, Question>()
        plans.forEach { p -> p.queue.forEach { queue.putIfAbsent(it.id, it) } }
        val union = HashMap<String, Question>()
        plans.forEach { p -> examPool(p.exam, qs).forEach { union[it.id] = it } }
        val sod = startOfDay(now)
        val done = logs.filter { it.at >= sod && it.questionId in union }.map { it.questionId }.toHashSet().size
        val unseen = plans.sumOf { it.unseen } // 近似：多场共享题时可能重复计
        val first = plans.first()
        return ExamPlan(first.exam, first.daysLeft, done + queue.size, done, queue.values.toList(), unseen, union.size, false, plans.size)
    }
}
