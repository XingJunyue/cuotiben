package app.cuotiben

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import app.cuotiben.data.ChatMsg
import app.cuotiben.data.Repo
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
import app.cuotiben.ui.Tabs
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
        nav { it.nav.tab = Tabs.REVIEW }; shot("02-review-empty")
        nav { it.nav.tab = Tabs.ASSISTANT }; shot("03-assistant-unconfigured")

        val now = System.currentTimeMillis()
        val ids = runBlocking {
            val seed = listOf(
                Triple("高等数学", "求极限 lim(x→0) (sin x − x) / x³", "计算失误"),
                Triple("高等数学", "设 f(x) 在 [0,1] 上连续，证明存在 ξ 使 f(ξ) = ξ", "思路没想到"),
                Triple("线性代数", "求矩阵 A 的特征值与特征向量", "概念不清"),
                Triple("线性代数", "判断向量组是否线性相关", "审题不清"),
                Triple("大学物理", "刚体绕定轴转动的角动量守恒条件", "概念不清"),
                Triple("大学英语", "完形填空第 7 空为什么选 however", "粗心"),
                Triple("大学英语", "阅读理解第 3 题主旨题选错", "审题不清"),
                Triple("线性代数", "求二次型的标准形与正交变换", "方法不会"),
                Triple("其他", "军理：我国国防的基本类型", "概念不清"),
            )
            seed.map { (s, t, cause) ->
                app.repo.save(Draft(subject = s, text = t, wrongAnswer = "我当时写的是 1/3", correctAnswer = "−1/6，用泰勒展开 sin x = x − x³/6 + o(x³)",
                    note = "先展开到三阶，再约分", errorCause = cause, tags = "期中卷", knowledge = "泰勒公式，等价无穷小")).id
            }
        }
        runBlocking {
            app.repo.review(ids[1], Rating.Again); app.repo.review(ids[2], Rating.Good); app.repo.review(ids[3], Rating.Hard)
            app.repo.setArchived(ids[4], true)
        }
        compose.runOnIdle { app.repo.saveExam(Exam("e1", "高数期末", Analysis.startOfDay(now) + 9 * Fsrs.DAY, listOf("高等数学"), now)) }
        nav { it.nav.tab = 0 }; waitText("我的错题本"); shot("10-home")
        // 书架往下滚，看到全部本子
        runCatching { compose.onNode(hasScrollToKeyAction()).performScrollToKey("book:大学英语") }
        shot("10b-shelf-books")
        nav { it.nav.book = "高等数学" }; waitText("求极限"); shot("14-notebook")
        nav { it.nav.book = null }; waitText("我的错题本")
        runCatching { compose.onNodeWithContentDescription("搜索").performTextInput("线性") }
        waitText("搜索结果"); shot("15-search")
        runCatching { compose.onNodeWithContentDescription("清空搜索").performClick() }
        nav { it.nav.tab = Tabs.REVIEW }; shot("11-review-tab")
        nav { it.nav.tab = Tabs.STATS }; shot("12-stats")
        nav { it.nav.tab = Tabs.ME }; shot("13-me")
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
        // 助手栏：随手问（带照片）+ 题目详情里问过的，都在最近的对话里；对话页有「存成错题」
        val fid = runBlocking {
            val img = File(app.cacheDir, "ask-shot.jpg").also { f ->
                val b = Bitmap.createBitmap(600, 420, Bitmap.Config.ARGB_8888)
                val cv = Canvas(b); cv.drawColor(android.graphics.Color.WHITE)
                val p = android.graphics.Paint().apply { color = android.graphics.Color.BLACK; textSize = 40f; isAntiAlias = true }
                cv.drawText("3. 求极限", 30f, 80f, p); cv.drawText("lim (1 − cos x) / x²", 30f, 160f, p); cv.drawText("x→0", 60f, 210f, p)
                f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            }
            val id = app.repo.createFreeChat("3. 求极限 lim(x→0) (1 − cos x) / x²", android.net.Uri.fromFile(img))
            val t = System.currentTimeMillis()
            app.repo.dao.insertChat(ChatMsg(questionId = ids[2], role = "user", content = "我错在哪", at = t - 3_600_000, kind = Repo.CHAT_MISTAKE))
            app.repo.dao.insertChat(ChatMsg(questionId = ids[2], role = "assistant", content = "你把特征方程写成了 |A + λE| = 0，符号反了。", at = t - 3_590_000))
            app.repo.dao.insertChat(ChatMsg(questionId = id, role = "user", content = "讲讲这道题", at = t - 60_000, kind = Repo.CHAT_EXPLAIN))
            app.repo.dao.insertChat(ChatMsg(questionId = id, role = "assistant", at = t - 50_000, content =
                // 截图里用纯文字（Robolectric 画不出 WebView 里的 KaTeX；真机上 LaTeX 照常渲染）
                "思路：分子 1 − cos x 在 x→0 时是二阶无穷小，用等价无穷小替换。\n\n" +
                "第一步：1 − cos x ~ x²/2，所以原式 = lim (x²/2) / x²。\n\n" +
                "答案：1/2\n\n想一想：如果分母换成 x³，结果会怎样？"))
            id
        }
        nav { it.nav.tab = Tabs.ASSISTANT }; waitText("最近的对话"); shot("16-assistant")
        nav { it.nav.thread = fid }; waitText("存成错题"); shot("17-assistant-chat")
        nav { it.nav.thread = null; it.nav.tab = 0 }
        nav { it.nav.push(Route.Subjects) }; shot("25-subjects")
        nav { it.nav.pop() }
        compose.runOnIdle {
            val p = app.repo.prefs
            p.aiChannels.firstOrNull()?.let { ch -> p.upsertChannel(ch.copy(name = "DeepSeek", baseUrl = "https://api.deepseek.com/v1", models = listOf("deepseek-chat", "deepseek-reasoner"), enabled = listOf("deepseek-chat"), ok = true, latencyMs = 640, vision = false, tools = true)) }
            val id2 = app.repo.newChannel()
            p.upsertChannel(p.channel(id2)!!.copy(name = "硅基流动", baseUrl = "https://api.siliconflow.cn/v1", models = listOf("Qwen/Qwen2.5-VL-72B-Instruct"), enabled = listOf("Qwen/Qwen2.5-VL-72B-Instruct")))
        }
        nav { it.nav.push(Route.Settings("ai")) }; shot("26-settings-ai")
        nav { it.nav.pop() }
        app.repo.prefs.aiChannels.firstOrNull()?.let { ch -> nav { it.nav.push(Route.Channel(ch.id)) }; shot("27-channel"); nav { it.nav.pop() } }
        nav { it.nav.push(Route.Settings("sync")) }; shot("28-sync")
        nav { it.nav.pop() }
        nav { it.nav.push(Route.Settings("sync-webdav")) }; shot("29-sync-webdav")
        nav { it.nav.pop() }
        nav { it.nav.tab = Tabs.ME }; shot("30-me")
        nav { it.nav.tab = 0 }
    }
}
