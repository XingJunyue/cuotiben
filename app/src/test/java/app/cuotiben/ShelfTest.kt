package app.cuotiben

import app.cuotiben.data.FreeChat
import app.cuotiben.data.Question
import app.cuotiben.data.Shelf
import app.cuotiben.data.Subject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import androidx.test.ext.junit.runners.AndroidJUnit4

/** 书架：按科目分本、计数、「未分类」、排序；随手问的纯函数（JSON 要 Robolectric）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ShelfTest {
    private val now = 1_000_000_000_000L
    private val day = 24L * 3600 * 1000
    private val subjects = listOf(Subject("s-math", "高等数学"), Subject("s-la", "线性代数"), Subject("s-phy", "大学物理"), Subject("s-en", "大学英语"), Subject("s-other", "其他"))
    private var n = 0
    private fun q(subject: String, sid: String = "", due: Long = now + day, archived: Boolean = false, created: Long = now - (n * 1000L)) =
        Question(id = "q${++n}", serial = n, subject = subject, subjectId = sid, createdAt = created, updatedAt = created, due = due, archived = archived)

    @Test fun groupsBySubjectWithCounts() {
        val qs = listOf(
            q("高等数学", "s-math", due = now - 1), q("高等数学", "s-math", due = now - 1), q("高等数学", "s-math"), q("高等数学", "s-math", archived = true, due = now - 1),
            q("线性代数", "s-la"), q("线性代数", "s-la", due = now - 5),
            q("大学物理", "s-phy", archived = true),
            // 改过名：名字还是旧的，但 id 对得上 → 仍归「大学英语」
            q("英语", "s-en"),
            // 未分类：其他、空科目、已不在列表里的科目
            q("其他", "s-other"), q(""), q("马原", "s-gone"),
        )
        val books = Shelf.books(qs, subjects, now)
        assertEquals(listOf("高等数学", "线性代数", "大学物理", "大学英语", Shelf.UNSORTED), books.map { it.key })
        val m = books[0]
        assertEquals(3, m.active); assertEquals(2, m.due); assertEquals(1, m.archived); assertEquals(4, m.total)
        assertEquals("已掌握的题不算要复习", 2, m.due)
        assertEquals(qs.filter { it.subjectId == "s-math" }.maxOf { it.createdAt }, m.lastAdded)
        val la = books[1]; assertEquals(2, la.active); assertEquals(1, la.due); assertEquals(0, la.archived)
        val phy = books[2]; assertEquals(0, phy.active); assertEquals(1, phy.archived)
        assertEquals(1, books[3].active)
        val u = books[4]; assertTrue(u.unsorted); assertEquals(3, u.active); assertEquals("s-other", u.subjectId)
        // 每道题恰好在一本里
        assertEquals(qs.size, books.sumOf { it.total })
        assertEquals(qs.size, books.sumOf { Shelf.questionsOf(it.key, qs, subjects).size })
    }

    @Test fun emptySubjectsStillGetABookButUnsortedOnlyWhenUsed() {
        val books = Shelf.books(listOf(q("高等数学", "s-math")), subjects, now)
        assertEquals(listOf("高等数学", "线性代数", "大学物理", "大学英语"), books.map { it.key })
        assertEquals(0, books[1].total); assertNull(books[1].lastAdded)
        assertTrue(Shelf.books(emptyList(), emptyList(), now).isEmpty())
    }

    @Test fun sortModes() {
        val a = q("高等数学", "s-math", due = now + 3 * day, created = now - 3 * day)
        val b = q("高等数学", "s-math", due = now - day, created = now - day)
        val c = q("高等数学", "s-math", due = now + day, created = now - 2 * day)
        assertEquals(listOf(b, c, a), Shelf.sort(listOf(a, b, c), 0))
        assertEquals(listOf(b, c, a), Shelf.sort(listOf(a, b, c), 1))
        assertEquals(listOf(a, c, b), Shelf.sort(listOf(a, b, c), 2))
    }

    @Test fun freeChatHelpers() {
        assertEquals("x = 2", FreeChat.answerFrom("先移项……\n\n**答案**：x = 2\n想一想：为什么？"))
        assertEquals("-1/6", FreeChat.answerFrom("步骤一\n最终答案: -1/6"))
        assertEquals("", FreeChat.answerFrom("只是提示，没有结论"))
        val l = listOf(FreeChat("free-a", "求极限\n第二行", "/x/a.jpg", 1L), FreeChat("free-b", "", null, 2L))
        assertEquals(l, FreeChat.decode(FreeChat.encode(l)))
        assertTrue(FreeChat.decode("[{\"id\":\"q1\"}]").isEmpty())
        assertEquals("求极限", FreeChat.title(l[0], "讲讲这道题"))
        assertEquals("∫x eˣ dx 怎么算", FreeChat.title(l[1], "∫x eˣ dx 怎么算"))
        assertEquals("拍照题", FreeChat.title(FreeChat("free-c", "", "/p.jpg", 0), "讲讲这道题"))
        assertTrue(FreeChat.isFree("free-a")); assertFalse(FreeChat.isFree("q1"))
    }
}
