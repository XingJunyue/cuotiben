package app.cuotiben

import app.cuotiben.data.AiTexts
import app.cuotiben.data.QImage
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.robolectric.annotation.Config

/** 0.5.1 AI 识题：解析 texts、LaTeX 反斜杠修复、只补空栏不覆盖已填内容、只读有图的分组。（org.json 需要 Robolectric） */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AiReadTest {
    private fun q(text: String = "", wrong: String = "", correct: String = "", groups: List<String> = listOf(QImage.Q)) =
        Question(id = "a", serial = 1, subject = "高等数学", text = text, wrongAnswer = wrong, correctAnswer = correct,
            images = QImage.encode(groups.mapIndexed { i, g -> QImage("a_$i", g) }), hasImage = groups.isNotEmpty(), createdAt = 1, updatedAt = 1)

    @Test fun parsesSubjectKnowledgeAndTextsInOneReply() {
        val names = listOf("高等数学", "线性代数")
        val out = "```json\n{\"subject\":\"高等数学\",\"knowledge_points\":[\"洛必达法则\"],\"texts\":{\"question\":\"求 \$\\\\lim_{x\\\\to 0}\\\\frac{\\\\sin x}{x}\$\",\"my_answer\":null,\"answer\":\"1\"}}\n```"
        val s = Repo.parseSuggestion(out, names)
        assertEquals("高等数学", s.subject)
        assertEquals(listOf("洛必达法则"), s.knowledge)
        assertEquals("求 \$\\lim_{x\\to 0}\\frac{\\sin x}{x}\$", s.texts!!.question)
        assertNull(s.texts!!.mine)
        assertEquals("1", s.texts!!.answer)
        // 没有 texts / 全是空：texts 为 null（老的归类回答照常解析）
        assertNull(Repo.parseSuggestion("{\"subject\":\"线性代数\",\"knowledge_points\":[]}", names).texts)
        assertNull(Repo.parseSuggestion("{\"subject\":\"线性代数\",\"texts\":{\"question\":\"\",\"answer\":\"null\"}}", names).texts)
    }

    @Test fun fixesUnescapedLatexBackslashes() {
        // 模型把 LaTeX 反斜杠直接写进 JSON：\frac 会变换页符、\alpha 直接报错
        val raw = "{\"subject\":\"高等数学\",\"texts\":{\"question\":\"\$\\frac{1}{2}+\\alpha\\neq\\theta\$\\n第二行\"}}"
        val s = Repo.parseSuggestion(raw, listOf("高等数学"))
        assertEquals("\$\\frac{1}{2}+\\alpha\\neq\\theta\$\n第二行", s.texts!!.question)
        // 已经正确转义的不动
        val ok = "{\"texts\":{\"question\":\"\\\\frac{a}{b}\"}}"
        assertEquals(ok, Repo.fixLatexEscapes(ok))
        assertEquals("{\"a\":\"\\u4e2d\\n\"}", Repo.fixLatexEscapes("{\"a\":\"\\u4e2d\\n\"}"))
    }

    @Test fun fillsOnlyBlankFieldsThatHaveImages() {
        val t = AiTexts("AI 题干", "AI 错解", "AI 答案")
        // 题干已由用户填：不覆盖；错解栏有图且空：补上；答案没有图：不补
        val a = q(text = "我自己写的题干", groups = listOf(QImage.Q, QImage.MINE))
        val f = Repo.fillBlanks(a, t)
        assertEquals("我自己写的题干", f.text)
        assertEquals("AI 错解", f.wrongAnswer)
        assertEquals("", f.correctAnswer)
        assertEquals(1, Repo.filledCount(a, f))
        assertEquals(listOf(QImage.MINE), Repo.textGroups(a))
        // 三栏全空、三组图都有：全补
        val b = q(groups = listOf(QImage.Q, QImage.MINE, QImage.ANS))
        val g = Repo.fillBlanks(b, t)
        assertEquals(listOf("AI 题干", "AI 错解", "AI 答案"), listOf(g.text, g.wrongAnswer, g.correctAnswer))
        // 都填了 / 没有图：不需要读
        assertFalse(Repo.needsTexts(q(text = "x", groups = listOf(QImage.Q))))
        assertFalse(Repo.needsTexts(q(groups = emptyList())))
        // AI 给了空白：不改
        assertEquals(b, Repo.fillBlanks(b, AiTexts("  ", null, null)))
    }

    @Test fun promptAsksTextsOnlyForRequestedGroups() {
        val none = Repo.analyzeSystem(emptyList())
        assertFalse(none.contains("texts"))
        val two = Repo.analyzeSystem(listOf(QImage.Q, QImage.ANS))
        assertTrue(two.contains("\"question\"")); assertTrue(two.contains("\"answer\"")); assertFalse(two.contains("\"my_answer\""))
        assertTrue(two.contains("LaTeX"))
        assertTrue("JSON 必须能被解析出结构", JSONObject("{\"texts\":{}}").has("texts"))
    }
}
