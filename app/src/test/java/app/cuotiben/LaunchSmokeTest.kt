package app.cuotiben

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.Draft
import app.cuotiben.data.Prefs
import app.cuotiben.fsrs.Rating
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 全新安装、未登录：启动应用，依次组合 错题 / 复习 / 统计 / 我的 四个页面（先空数据，再加几道题）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class LaunchSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun cycleTabs(label: String) {
        for (t in listOf(0, 1, 2, 3, 0)) {
            compose.activityRule.scenario.onActivity { it.nav.tab = t }
            compose.waitForIdle()
            compose.onRoot().assertExists()
            println("SMOKE[$label] tab $t composed OK")
        }
    }

    @Test fun freshInstallLaunchesAndComposesAllTabs() {
        val app = ApplicationProvider.getApplicationContext<CuotiApp>()
        CrashGuard.pending(app)?.let { println("SMOKE crash recorded during launch:\n$it") }
        app.initErrors.forEach { (n, e) -> println("SMOKE init step failed: $n"); e.printStackTrace(System.out) }
        // 测试环境里没有的东西不算应用的错（目前没有例外）
        assertTrue("init errors: " + app.initErrors.map { it.first + ": " + it.second }, app.initErrors.isEmpty())
        assertTrue(app.repoReady)
        assertEquals(Prefs.DEFAULT_ACCOUNT, app.repo.prefs.account)
        assertEquals("cuotiben-518008", app.repo.prefs.gcpProject)
        // 全新安装：先出一次性课程勾选（盖在主界面上，主界面照常组合）
        compose.waitUntil(5000) { app.repo.subjectsInitDone }
        compose.waitForIdle()
        assertTrue("应先显示课程勾选", app.repo.subjectsNeedSetup)
        assertTrue("课程勾选没出来", compose.onAllNodesWithText("这学期有哪些课？", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue("底栏没出来", compose.onAllNodesWithText("我的", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        cycleTabs("setup")
        compose.runOnIdle { app.repo.completeSubjectSetup(listOf("高等数学", "线性代数", "其他")) }
        compose.waitForIdle()
        assertFalse(app.repo.subjectsNeedSetup)
        assertTrue("勾选后应消失", compose.onAllNodesWithText("这学期有哪些课？", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        // 笔记本按科目 id 映射
        val sid = app.repo.subjectByName("高等数学")!!.id
        app.repo.prefs.notebookMap = "{\"$sid\":\"notebooks/0f1e2d3c-aaaa-bbbb-cccc-1234567890ab\"}"
        assertEquals("https://notebook.google.com/notebook/0f1e2d3c-aaaa-bbbb-cccc-1234567890ab", app.repo.notebookUrl(sid))
        app.repo.prefs.notebookMap = "{}"
        compose.waitForIdle()
        assertTrue("底栏没出来", compose.onAllNodesWithText("我的", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        println("SMOKE MainActivity launched, Compose root present")
        cycleTabs("empty")

        runBlocking {
            val ids = listOf("高等数学", "大学物理", "线性代数").mapIndexed { i, s ->
                app.repo.save(Draft(subject = s, text = "题目 $i：已知 x + $i = 3，求 x", wrongAnswer = "x = $i", correctAnswer = "x = ${3 - i}", tags = "方程", knowledge = "一元一次方程")).id
            }
            app.repo.review(ids[0], Rating.Again)
            app.repo.review(ids[1], Rating.Good)
        }
        compose.waitForIdle()
        cycleTabs("data")
        // 科目管理页 + 编辑页（科目页签）也组合一遍
        compose.runOnIdle { app.repo.prefs.aiBaseUrl = "https://ai.invalid/v1"; app.repo.prefs.aiModel = "m"; app.repo.prefs.setAiKey("k") }
        for (r in listOf(app.cuotiben.ui.Route.Subjects, app.cuotiben.ui.Route.Edit(null))) {
            compose.activityRule.scenario.onActivity { it.nav.push(r) }
            compose.waitForIdle()
            compose.onRoot().assertExists()
            println("SMOKE route $r composed OK")
            compose.activityRule.scenario.onActivity { it.nav.pop() }
            compose.waitForIdle()
        }
        assertTrue("科目管理里应有新科目", app.repo.subjects.map { it.name }.containsAll(listOf("高等数学", "大学物理", "线性代数")))
        Thread.sleep(500); compose.waitForIdle()
        val crash = CrashGuard.pending(app)
        if (crash != null) println("SMOKE background crash recorded:\n$crash")
        assertTrue("后台线程有未捕获异常：\n$crash", crash == null)
    }
}

/** 崩溃安全网：有上次的崩溃记录时先显示「上次崩溃了」，点「继续」后进入应用并清掉记录。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class CrashScreenTest {
    @Test fun showsLastCrashThenContinues() {
        val app = ApplicationProvider.getApplicationContext<CuotiApp>()
        CrashGuard.record(app, "测试", IllegalStateException("boom"))
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            sc.onActivity { a ->
                val root = a.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
                assertTrue("应先显示崩溃页", root is android.widget.LinearLayout)
                fun find(v: android.view.View): android.widget.Button? =
                    if (v is android.widget.Button && v.text == "继续") v
                    else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
                find(root)!!.performClick()
            }
            sc.onActivity { a ->
                val root = a.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
                assertTrue("继续后应进入 Compose", root is androidx.compose.ui.platform.ComposeView)
            }
        }
        assertFalse(CrashGuard.file(app).exists())
    }
}
