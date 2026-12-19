package app.cuotiben

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.Analysis
import app.cuotiben.data.Draft
import app.cuotiben.data.Exam
import app.cuotiben.fsrs.Fsrs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 0.5.1 首页考前冲刺堆叠卡：多场可左右滑动、有页码圆点；只有一场时没有圆点；该科没题时提示去拍第一道。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ExamStackTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun has(t: String) = compose.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasDesc(t: String) = compose.onAllNodesWithContentDescription(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(msg: String, f: () -> Boolean) { runCatching { compose.waitUntil(5000) { f() } }; assertTrue(msg, f()) }

    @Test fun stackSwipesBetweenExamsAndSingleHasNoDots() {
        val app = ApplicationProvider.getApplicationContext<CuotiApp>()
        compose.waitUntil(5000) { app.repo.subjectsInitDone }
        compose.runOnIdle { app.repo.completeSubjectSetup(listOf("高等数学", "无机化学", "其他")) }
        runBlocking { (1..3).forEach { app.repo.save(Draft(subject = "高等数学", text = "高数题 $it")) } }
        val now = System.currentTimeMillis(); val sod = Analysis.startOfDay(now)
        compose.runOnIdle { app.repo.saveExam(Exam("m", "高数期末", sod + 30 * Fsrs.DAY, listOf("高等数学"), now)) }
        compose.activityRule.scenario.onActivity { it.nav.tab = 0 }
        compose.waitForIdle()

        // 只有一场：一张卡，没有堆叠翻页和圆点
        waitFor("单场考试卡") { hasDesc("考试卡 高数期末") }
        waitFor("今日进度一句话") { has("考前还剩") }
        assertFalse("单场不该有圆点", hasTag("examDots"))
        assertFalse("单场不该有翻页", hasTag("examPager"))

        // 再加一场更近的化学（该科没题）：堆叠 + 圆点，第一张是化学
        compose.runOnIdle { app.repo.saveExam(Exam("c", "无机化学期末", sod + 18 * Fsrs.DAY, listOf("无机化学"), now)) }
        compose.waitForIdle()
        waitFor("多场应有圆点") { hasTag("examDots") }
        assertTrue(hasTag("examPager"))
        waitFor("第一页是最近的化学") { hasDesc("第 1 场，共 2 场") }
        waitFor("化学没题时提示去拍第一道") { has("还没题，去拍第一道") }
        assertFalse("化学卡不能算高数的题（不应出现 0/0 进度）", has("今日 0/0"))

        compose.onNodeWithTag("examPager", useUnmergedTree = true).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        waitFor("左滑到第二场") { hasDesc("第 2 场，共 2 场") }
        waitFor("第二张是高数") { has("考前还剩") }
    }
}
