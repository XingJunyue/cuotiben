package app.cuotiben.fsrs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FsrsTest {
    private val f = Fsrs()
    private val t0 = 1_760_000_000_000L

    @Test fun newCardInitialStability() {
        val s = f.review(Card(), Rating.Good, t0)
        assertEquals(3.173, s.card.stability, 1e-6)
        assertEquals(CardState.REVIEW, s.card.state)
        assertEquals(3L * Fsrs.DAY, s.intervalMs)
    }

    @Test fun againIsShortAndRelearns() {
        val c = f.review(Card(), Rating.Good, t0).card
        val later = c.due + Fsrs.DAY
        val again = f.review(c, Rating.Again, later)
        assertEquals(10 * Fsrs.MIN, again.intervalMs)
        assertEquals(CardState.RELEARNING, again.card.state)
        assertEquals(1, again.card.lapses)
        assertTrue(again.card.stability < c.stability)
    }

    @Test fun ratingsAreMonotonic() {
        val c = f.review(Card(), Rating.Good, t0).card
        val p = f.preview(c, c.due)
        assertTrue(p[Rating.Hard]!! <= p[Rating.Good]!!)
        assertTrue(p[Rating.Good]!! <= p[Rating.Easy]!!)
    }

    @Test fun retrievabilityAtIntervalIsTarget() {
        assertEquals(0.9, f.retrievability(10.0, 10.0), 1e-9)
    }

    @Test fun difficultyBounded() {
        var c = Card(); var t = t0
        repeat(12) { val s = f.review(c, Rating.Again, t); c = s.card; t += Fsrs.DAY * 2 }
        assertTrue(c.difficulty in 1.0..10.0)
    }
}
