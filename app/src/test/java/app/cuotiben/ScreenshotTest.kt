package app.cuotiben

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.Analysis
import app.cuotiben.data.Draft
import app.cuotiben.data.Exam
import app.cuotiben.fsrs.Fsrs
import app.cuotiben.fsrs.Rating
import app.cuotiben.ui.Route
import app.cuotiben.ui.ReviewMode
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 主要页面截图（给人看，不做像素比对）：app/build/shots 下的 PNG，CI 上作为 screenshots 制品上传。
 * 只截图、不断言内容；渲染出问题不让 CI 变红（失败只打印）。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
class ScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val out = File("build/shots").apply { mkdirs() }

    private fun settle(ms: Long = 600) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { compose.mainClock.advanceTimeBy(100); Thread.sleep(50) }
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        settle()
        runCatching {
            compose.activityRule.scenario.onActivity { a ->
                val v = a.window.decorView
                val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                v.draw(Canvas(b))
                File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            println("SHOT $name OK")
        }.onFailure { println("SHOT $name failed: $it") }
    }

    private fun waitText(t: String) = runCatching {
        compose.waitUntil(5000) { compose.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun nav(f: (MainActivity) -> Unit) { compose.activityRule.scenario.onActivity(f); compose.waitForIdle() }

    @Test fun mainScreens() {
        val app = ApplicationProvider.getApplicationContext<CuotiApp>()
        compose.waitUntil(5000) { app.repo.subjectsInitDone }
        shot("00-first-run")
        compose.runOnIdle { app.repo.completeSubjectSetup(listOf("高等数学", "线性代数", "大学物理", "大学英语")) }
        compose.waitForIdle()
        shot("01-home-empty")
        nav { it.nav.tab = 1 }; shot("02-review-empty")

        val now = System.currentTimeMillis()
        val ids = runBlocking {
            val seed = listOf(
                Triple("高等数学", "求极限 lim(x→0) (sin x − x) / x³", "计算失误"),
                Triple("高等数学", "设 f(x) 在 [0,1] 上连续，证明存在 ξ 使 f(ξ) = ξ", "思路没想到"),
                Triple("线性代数", "求矩阵 A 的特征值与特征向量", "概念不清"),
                Triple("线性代数", "判断向量组是否线性相关", "审题不清"),
                Triple("大学物理", "刚体绕定轴转动的角动量守恒条件", "概念不清"),
                Triple("大学英语", "完形填空第 7 空为什么选 however", "粗心"),
            )
            seed.map { (s, t, cause) ->
                app.repo.save(Draft(subject = s, text = t, wrongAnswer = "我当时写的是 1/3", correctAnswer = "−1/6，用泰勒展开 sin x = x − x³/6 + o(x³)",
                    note = "先展开到三阶，再约分", errorCause = cause, tags = "期中卷", knowledge = "泰勒公式，等价无穷小")).id
            }
        }
        runBlocking {
            app.repo.review(ids[1], Rating.Again); app.repo.review(ids[2], Rating.Good); app.repo.review(ids[3], Rating.Hard)
        }
        compose.runOnIdle { app.repo.saveExam(Exam("e1", "高数期末", Analysis.startOfDay(now) + 9 * Fsrs.DAY, listOf("高等数学"), now)) }
        nav { it.nav.tab = 0 }; waitText("求极限"); shot("10-home")
        nav { it.nav.tab = 1 }; shot("11-review-tab")
        nav { it.nav.tab = 2 }; shot("12-stats")
        nav { it.nav.tab = 3 }; shot("13-me")
        nav { it.nav.tab = 0 }
        nav { it.nav.push(Route.Detail(ids[0])) }; waitText("求极限"); shot("20-detail")
        nav { it.nav.pop() }
        nav { it.nav.push(Route.Edit(null)) }; shot("21-edit-new")
        nav { it.nav.pop() }
        nav { it.nav.push(Route.Review(ReviewMode.Due)) }; shot("22-review-session")
        nav { it.nav.pop() }
        nav { it.nav.push(Route.Exam) }; shot("23-exam")
        nav { it.nav.pop() }
        compose.runOnIdle { app.repo.prefs.aiBaseUrl = "https://ai.invalid/v1"; app.repo.prefs.aiModel = "m"; app.repo.prefs.setAiKey("k") }
        nav { it.nav.push(Route.Detail(ids[2], chat = true)) }; shot("24-chat")
        nav { it.nav.pop() }
        nav { it.nav.push(Route.Subjects) }; shot("25-subjects")
        nav { it.nav.pop() }
        nav { it.nav.push(Route.Settings("ai")) }; shot("26-settings-ai")
        nav { it.nav.pop() }
    }
}
