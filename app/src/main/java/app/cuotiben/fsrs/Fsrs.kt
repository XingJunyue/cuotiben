/*
 * FSRS-5 scheduler — a compact Kotlin port of the Free Spaced Repetition Scheduler.
 * Algorithm and default parameters: open-spaced-repetition (https://github.com/open-spaced-repetition),
 * MIT License, Copyright (c) open-spaced-repetition contributors. See THIRD_PARTY_NOTICES.md.
 */
package app.cuotiben.fsrs

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

enum class Rating(val g: Int) { Again(1), Hard(2), Good(3), Easy(4) }

object CardState { const val NEW = 0; const val LEARNING = 1; const val REVIEW = 2; const val RELEARNING = 3 }

data class Card(
    val state: Int = CardState.NEW,
    val stability: Double = 0.0,
    val difficulty: Double = 0.0,
    val due: Long = 0L,
    val lastReview: Long = 0L,
    val reps: Int = 0,
    val lapses: Int = 0,
)

data class Scheduled(val card: Card, val intervalMs: Long, val elapsedDays: Double)

class Fsrs(
    private val w: DoubleArray = DEFAULT_W,
    private val desiredRetention: Double = 0.9,
    private val maxIntervalDays: Int = 36500,
) {
    companion object {
        val DEFAULT_W = doubleArrayOf(
            0.40255, 1.18385, 3.173, 15.69105, 7.1949, 0.5345, 1.4604, 0.0046, 1.54575, 0.1192,
            1.01925, 1.9395, 0.11, 0.29605, 2.2698, 0.2315, 2.9898, 0.51655, 0.6621,
        )
        const val DECAY = -0.5
        val FACTOR = 0.9.pow(1.0 / DECAY) - 1.0 // = 19/81
        const val DAY = 86_400_000L
        const val MIN = 60_000L
    }

    fun retrievability(elapsedDays: Double, s: Double): Double =
        if (s <= 0) 0.0 else (1.0 + FACTOR * elapsedDays / s).pow(DECAY)

    /** 当前（now 时刻）的可提取度，新卡为 0。 */
    fun retrievabilityAt(c: Card, now: Long): Double =
        if (c.state == CardState.NEW) 0.0 else retrievability(max(0.0, (now - c.lastReview).toDouble() / DAY), c.stability)

    private fun initS(g: Int) = max(w[g - 1], 0.1)
    private fun initD(g: Int) = clampD(w[4] - exp(w[5] * (g - 1)) + 1)
    private fun clampD(d: Double) = min(max(d, 1.0), 10.0)

    private fun nextD(d: Double, g: Int): Double {
        val delta = -w[6] * (g - 3)
        val dp = d + delta * (10.0 - d) / 9.0          // FSRS-5 linear damping
        return clampD(w[7] * initD(4) + (1 - w[7]) * dp) // mean reversion
    }

    private fun recallS(d: Double, s: Double, r: Double, g: Int): Double {
        val hard = if (g == 2) w[15] else 1.0
        val easy = if (g == 4) w[16] else 1.0
        return s * (1 + exp(w[8]) * (11 - d) * s.pow(-w[9]) * (exp(w[10] * (1 - r)) - 1) * hard * easy)
    }

    private fun forgetS(d: Double, s: Double, r: Double): Double =
        min(w[11] * d.pow(-w[12]) * ((s + 1).pow(w[13]) - 1) * exp(w[14] * (1 - r)), s)

    private fun shortTermS(s: Double, g: Int) = s * exp(w[17] * (g - 3 + w[18]))

    fun intervalDays(s: Double): Long {
        val i = s / FACTOR * (desiredRetention.pow(1.0 / DECAY) - 1)
        return min(max(i.roundToLong(), 1L), maxIntervalDays.toLong())
    }

    fun review(c: Card, rating: Rating, now: Long): Scheduled {
        val g = rating.g
        val elapsed = if (c.state == CardState.NEW) 0.0 else max(0.0, (now - c.lastReview).toDouble() / DAY)
        val s: Double
        val d: Double
        if (c.state == CardState.NEW) {
            s = initS(g); d = initD(g)
        } else {
            d = nextD(c.difficulty, g)
            s = if (elapsed < 1.0) shortTermS(c.stability, g)
            else {
                val r = retrievability(elapsed, c.stability)
                if (g == 1) forgetS(c.difficulty, c.stability, r) else recallS(c.difficulty, c.stability, r, g)
            }
        }
        val sClamped = min(max(s, 0.01), 36500.0)
        val lapses = c.lapses + if (g == 1 && c.state == CardState.REVIEW) 1 else 0
        val (state, ivl) = when {
            g == 1 -> (if (c.state == CardState.REVIEW || c.state == CardState.RELEARNING) CardState.RELEARNING else CardState.LEARNING) to 10 * MIN
            g == 2 && c.state == CardState.NEW -> CardState.LEARNING to max(DAY / 2, intervalDays(sClamped) * DAY / 2)
            else -> CardState.REVIEW to intervalDays(sClamped) * DAY
        }
        return Scheduled(
            Card(state, sClamped, d, now + ivl, now, c.reps + 1, lapses),
            ivl, elapsed,
        )
    }

    /** 四个评分各自的下次间隔（毫秒），用于按钮下方的提示。 */
    fun preview(c: Card, now: Long): Map<Rating, Long> = Rating.values().associateWith { review(c, it, now).intervalMs }
}

fun formatInterval(ms: Long): String = when {
    ms < Fsrs.DAY / 24 -> "${max(1, ms / Fsrs.MIN)} 分钟"
    ms < Fsrs.DAY -> "${ms / (Fsrs.DAY / 24)} 小时"
    ms < 30 * Fsrs.DAY -> "${(ms + Fsrs.DAY / 2) / Fsrs.DAY} 天"
    ms < 365 * Fsrs.DAY -> "${"%.1f".format(ms.toDouble() / (30 * Fsrs.DAY))} 个月"
    else -> "${"%.1f".format(ms.toDouble() / (365 * Fsrs.DAY))} 年"
}
