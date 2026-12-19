package app.cuotiben

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.Draft
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 0.5.3 AI 参考答案：解析、不覆盖已有答案、用户改答案后去掉标记、提示词、开关默认开。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AiAnswerTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()
    private fun q(correct: String = "", ai: Boolean = false) =
        Question(id = "a", serial = 1, subject = "高等数学", text = "求 lim sinx/x", correctAnswer = correct, aiAnswer = ai, createdAt = 1, updatedAt = 1)

    @Test fun parsesReferenceAnswerWithLatex() {
        val names = listOf("高等数学")
        // 模型没转义的 LaTeX 反斜杠也能读
        val raw = "```json\n{\"subject\":\"高等数学\",\"knowledge_points\":[\"重要极限\"],\"reference_answer\":\"答案：1\\n由 \$\\lim_{x\\to0}\\frac{\\sin x}{x}=1\$ 得\"}\n```"
        val s = Repo.parseSuggestion(raw, names)
        assertEquals("答案：1\n由 \$\\lim_{x\\to0}\\frac{\\sin x}{x}=1\$ 得", s.answer)
        assertNull(Repo.parseSuggestion("{\"subject\":\"高等数学\",\"reference_answer\":null}", names).answer)
        assertNull(Repo.parseSuggestion("{\"subject\":\"高等数学\"}", names).answer)
        // 只在要答案时才在提示词里要
        assertTrue(Repo.analyzeSystem(emptyList(), wantAnswer = true).contains("reference_answer"))
        assertFalse(Repo.analyzeSystem(emptyList()).contains("reference_answer"))
        assertTrue(Repo.analyzeSystem(listOf("q"), wantAnswer = true).let { it.contains("texts") && it.contains("reference_answer") })
    }

    @Test fun neverOverwritesUserAnswer() {
        assertEquals("x=2", Repo.withAiAnswer(q(correct = "x=2"), "x=3").correctAnswer)
        assertFalse(Repo.withAiAnswer(q(correct = "x=2"), "x=3").aiAnswer)
        Repo.withAiAnswer(q(), " 1 ").let { assertEquals("1", it.correctAnswer); assertTrue(it.aiAnswer) }
        // 空 / "null" 不填
        assertEquals(q(), Repo.withAiAnswer(q(), "  "))
        assertEquals(q(), Repo.withAiAnswer(q(), "null"))
    }

    @Test fun flagClearsWhenAnswerEdited() {
        val ai = q(correct = "1", ai = true)
        assertTrue("没改答案：照旧标着", Repo.keepAiFlag(ai, ai.copy(note = "n")))
        assertFalse("改了答案：去掉标记", Repo.keepAiFlag(ai, ai.copy(correctAnswer = "1（我核对过）")))
        assertFalse("清空答案：去掉标记", Repo.keepAiFlag(ai, ai.copy(correctAnswer = "")))
        assertTrue("撤销显式放回标记", Repo.keepAiFlag(q(correct = "2"), ai))
    }

    @Test fun repoSaveClearsFlagOnlyWhenUserChangesAnswer() = runBlocking {
        val repo = app.repo
        assertTrue("开关默认开", repo.prefs.aiAutoAnswer)
        repo.completeSubjectSetup(listOf("高等数学"))
        val base = repo.save(Draft(subject = "高等数学", text = "求 lim sinx/x"))
        repo.dao.upsert(repo.dao.get(base.id)!!.copy(correctAnswer = "1", aiAnswer = true))
        val d = Draft(id = base.id, subject = "高等数学", subjectId = base.subjectId, text = "求 lim sinx/x", correctAnswer = "1", note = "看懂了")
        assertTrue("只改笔记：标记还在", repo.save(d).aiAnswer)
        val edited = repo.save(d.copy(correctAnswer = "1，用夹逼准则"))
        assertFalse("改了答案：标记去掉", edited.aiAnswer)
        assertEquals("1，用夹逼准则", edited.correctAnswer)
        // 没配 AI：不能要答案；答案已有：也不能
        assertFalse(repo.canAiAnswer(edited.copy(correctAnswer = "")))
        repo.prefs.aiBaseUrl = "https://ai.invalid/v1"; repo.prefs.aiModel = "m"; repo.prefs.setAiKey("k")
        assertTrue(repo.canAiAnswer(edited.copy(correctAnswer = "")))
        assertFalse(repo.canAiAnswer(edited))
        // 有图但渠道不能看图：不要
        repo.prefs.aiVision = false
        assertFalse(repo.canAiAnswer(edited.copy(correctAnswer = "", hasImage = true, images = "[{\"k\":\"a_1\",\"g\":\"q\",\"d\":null,\"u\":false}]")))
    }
}
