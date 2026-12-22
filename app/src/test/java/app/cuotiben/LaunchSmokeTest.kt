package app.cuotiben

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.Analysis
import app.cuotiben.data.Backends
import app.cuotiben.data.Draft
import app.cuotiben.data.Exam
import app.cuotiben.data.QImage
import app.cuotiben.data.Prefs
import app.cuotiben.ui.Route
import app.cuotiben.fsrs.Rating
import app.cuotiben.fsrs.Fsrs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import app.cuotiben.data.Repo
import app.cuotiben.data.ChatMsg
import app.cuotiben.ui.Tabs
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 全新安装、未登录：启动应用，依次组合 错题 / 助手 / 复习 / 统计 / 我的 五个页面（先空数据，再加几道题）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class LaunchSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun cycleTabs(label: String) {
        for (t in listOf(0, 1, 2, 3, 4, 0)) {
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
        // 初始化在 IO 线程、状态从后台写入，CI 机器慢时重组会晚几帧：等到具体节点出来再断言（build 36 偶发失败）
        fun nodes(t: String) = compose.onAllNodesWithText(t, useUnmergedTree = true).fetchSemanticsNodes()
        compose.waitUntil(20_000) { app.repo.subjectsInitDone }
        compose.waitForIdle()
        assertTrue("应先显示课程勾选", app.repo.subjectsNeedSetup)
        runCatching { compose.waitUntil(20_000) { nodes("这学期有哪些课？").isNotEmpty() } }
        if (nodes("这学期有哪些课？").isEmpty()) {
            // 诊断：把当前界面树、崩溃记录和状态带进失败信息
            val tree = runCatching { compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).fetchSemanticsNodes().joinToString("\n---\n") { n -> n.config.toString() + " children=" + n.children.size } }.getOrElse { it.toString() }
            val texts = runCatching { compose.onAllNodes(androidx.compose.ui.test.hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes().take(60).joinToString(" | ") { n -> n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.joinToString("") ?: "" } }.getOrElse { it.toString() }
            val st = "needSetup=${app.repo.subjectsNeedSetup} init=${app.repo.subjectsInitDone} setupDone=${app.repo.prefs.subjectsSetupDone} subjects=${app.repo.subjects.size} crash=${CrashGuard.pending(app)?.take(1500)}"
            var content = ""
            compose.activityRule.scenario.onActivity { a -> content = a.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)?.javaClass?.name ?: "null" }
            throw AssertionError("课程勾选没出来\n$st\ncontent=$content\nroots=$tree\ntexts=$texts")
        }
        runCatching { compose.waitUntil(10_000) { nodes("我的").isNotEmpty() } }
        assertTrue("底栏没出来", nodes("我的").isNotEmpty())
        cycleTabs("setup")
        compose.runOnIdle { app.repo.completeSubjectSetup(listOf("高等数学", "线性代数", "其他")) }
        compose.waitForIdle()
        assertFalse(app.repo.subjectsNeedSetup)
        runCatching { compose.waitUntil(20_000) { nodes("这学期有哪些课？").isEmpty() } }
        assertTrue("勾选后应消失", nodes("这学期有哪些课？").isEmpty())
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
        for (r in listOf(Route.Subjects, Route.Edit(null))) {
            compose.activityRule.scenario.onActivity { it.nav.push(r) }
            compose.waitForIdle()
            compose.onRoot().assertExists()
            println("SMOKE route $r composed OK")
            compose.activityRule.scenario.onActivity { it.nav.pop() }
            compose.waitForIdle()
        }
        assertTrue("科目管理里应有新科目", app.repo.subjects.map { it.name }.containsAll(listOf("高等数学", "大学物理", "线性代数")))

        // —— 0.2.0 新屏幕：考试列表、题目详情（多图分组 + 错因）、助手对话、分享图片 → 裁剪 → 保存、搜索、筛选 ——
        fun has(t: String) = compose.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun hasDesc(t: String) = compose.onAllNodesWithContentDescription(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        // Room 的查询在后台线程，waitForIdle 不会等它：内容类断言一律 waitUntil
        fun waitText(t: String, msg: String) { runCatching { compose.waitUntil(5000) { has(t) } }; assertTrue(msg, has(t)) }
        fun waitDesc(t: String, msg: String) { runCatching { compose.waitUntil(5000) { hasDesc(t) } }; assertTrue(msg, hasDesc(t)) }
        fun push(r: Route) { compose.activityRule.scenario.onActivity { it.nav.push(r) }; compose.waitForIdle(); compose.onRoot().assertExists(); println("SMOKE route $r composed OK") }
        fun pop() { compose.activityRule.scenario.onActivity { it.nav.pop() }; compose.waitForIdle() }
        val now = System.currentTimeMillis()
        compose.runOnIdle { app.repo.saveExam(Exam("e1", "高数期末", Analysis.startOfDay(now) + 5 * Fsrs.DAY, listOf("高等数学"), now)) }
        compose.waitForIdle()
        cycleTabs("exam")
        waitText("高数期末", "首页应显示最近一场考试")
        push(Route.Exam); waitText("添加考试", "考试页主按钮"); waitText("高数期末", "考试列表"); pop()

        val qid = runBlocking { app.repo.dao.all().first { it.subject == "高等数学" }.id }
        push(Route.Detail(qid)); waitText("计算失误", "错因芯片"); waitText("问助手", "问助手主按钮"); pop()
        push(Route.Detail(qid, chat = true)); waitText("开始讲解", "对话 sheet 应出来"); pop()

        // 分享进来一张截图：直接进裁剪
        val shot = java.io.File(app.cacheDir, "smoke-shot.jpg").also { f ->
            val b = android.graphics.Bitmap.createBitmap(120, 160, android.graphics.Bitmap.Config.ARGB_8888)
            f.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        }
        val before = runBlocking { app.repo.dao.all().size }
        push(Route.Edit(null, listOf(shot.path)))
        compose.waitUntil(5000) { has("用这张") && !hasDesc("加载中") } // 图片读出来了按钮才可点
        assertTrue(hasDesc("旋转 90°"))
        compose.onNodeWithText("用这张").performClick()
        compose.waitUntil(5000) { !has("用这张") && hasDesc("移除题干") }
        compose.onNodeWithText("保存这道题").performClick()
        compose.waitUntil(5000) { runBlocking { app.repo.dao.all().size } == before + 1 }
        compose.waitForIdle()
        val withImg = runBlocking { app.repo.dao.all().first { it.imageList.isNotEmpty() } }
        assertEquals(QImage.Q, withImg.imageList.single().group)
        push(Route.Detail(withImg.id)); waitText("题干图", "题干图分组"); pop()

        // 搜索 + 筛选 sheet
        compose.activityRule.scenario.onActivity { it.nav.stack.clear(); it.nav.tab = 0 }
        compose.waitForIdle()
        waitDesc("搜索", "搜索图标")
        compose.onNodeWithContentDescription("搜索").performClick(); compose.waitForIdle()
        waitText("搜全部科目", "书架上的全局搜索框")
        waitDesc("筛选", "筛选图标")
        compose.onNodeWithContentDescription("筛选").performClick(); compose.waitForIdle()
        waitText("掌握情况", "筛选 sheet")
        compose.onAllNodesWithContentDescription("关闭").onFirst().performClick(); compose.waitForIdle()
        assertFalse("筛选 sheet 应关上", has("掌握情况"))
        waitDesc("拍错题", "首页拍错题按钮")

        // 0.3.1 书架：每门科目一本，点开是这本的题；返回键回书架
        waitText("我的错题本", "书架标题")
        assertTrue("书架上应有高等数学这本", runCatching { compose.waitUntil(5000) { compose.onAllNodesWithContentDescription("高等数学错题本", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }.isSuccess)
        compose.onAllNodesWithContentDescription("高等数学错题本", substring = true, useUnmergedTree = true).onFirst().performClick(); compose.waitForIdle()
        compose.activityRule.scenario.onActivity { assertEquals("高等数学", it.nav.book) }
        waitDesc("返回书架", "本子页的返回键")
        waitText("在学的题", "本子里的题目区")
        waitText("最近记的", "本子里的排序")
        waitText("题目 0", "高等数学这本里的题")
        assertFalse("别的科目的题不该出现在这本里", has("题目 1："))
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle()
        compose.activityRule.scenario.onActivity { assertEquals(null, it.nav.book) }
        waitText("我的错题本", "返回后回到书架")
        // 空的本子：拍第一道错题
        compose.runOnIdle { app.repo.addSubject("离散数学") }
        compose.activityRule.scenario.onActivity { it.nav.book = "离散数学" }; compose.waitForIdle()
        waitText("拍第一道错题", "空本子的空状态")
        compose.activityRule.scenario.onActivity { it.nav.book = null }; compose.waitForIdle()

        // 0.3.1 助手栏：首页（拍题问 / 打字问）+ 最近的对话；随手问的对话页有「存成错题」
        compose.activityRule.scenario.onActivity { it.nav.tab = Tabs.ASSISTANT }; compose.waitForIdle()
        waitText("问一道题", "助手首页")
        waitText("拍题问", "拍题问按钮")
        waitText("最近的对话", "最近的对话")
        val fid = runBlocking {
            val id = app.repo.createFreeChat("求 lim(x→0) sin x / x", null)
            val t = System.currentTimeMillis()
            app.repo.dao.insertChat(ChatMsg(questionId = id, role = "user", content = "讲讲这道题", at = t, kind = Repo.CHAT_EXPLAIN))
            app.repo.dao.insertChat(ChatMsg(questionId = id, role = "assistant", content = "重要极限。\n\n答案：1", at = t + 1))
            id
        }
        waitText("求 lim(x→0) sin x / x", "随手问进了最近的对话")
        compose.activityRule.scenario.onActivity { it.nav.thread = fid }; compose.waitForIdle()
        waitText("存成错题", "存成错题按钮")
        val n0 = runBlocking { app.repo.dao.all().size }
        compose.onNodeWithText("存成错题").performClick()
        compose.waitUntil(5000) { runBlocking { app.repo.dao.all().size } == n0 + 1 }
        // 存完（挪对话、删临时数据）才会跳到新题目的对话
        var opened = false
        runCatching { compose.waitUntil(5000) { compose.activityRule.scenario.onActivity { a -> opened = a.nav.thread == null && a.nav.stack.lastOrNull() is Route.Detail }; opened } }
        compose.waitForIdle()
        compose.activityRule.scenario.onActivity { assertEquals(null, it.nav.thread); assertTrue(it.nav.stack.lastOrNull() is Route.Detail) }
        assertTrue("对话应挪进新题", runBlocking { app.repo.dao.chatFor(fid).isEmpty() })
        pop()
        compose.activityRule.scenario.onActivity { it.nav.stack.clear(); it.nav.tab = 0 }
        compose.waitForIdle()
        // 0.3 重设计：二级设置页、首页拍题入口（Robolectric 里没有相机，只要不崩）
        for (sec in listOf("ai", "notebook", "data")) { push(Route.Settings(sec)); pop() }
        // 0.5.0：同步页（选后端 + 文件备份打样）、各后端设置页、讲题助手渠道列表与渠道编辑
        push(Route.Settings("sync"))
        waitText("同步到哪里", "同步页：选后端"); waitText("坚果云", "WebDAV 后端"); waitText("文件备份", "文件备份卡片"); waitText("即将推出", "文件备份打样")
        if (!Backends.baiduAvailable) waitText("即将支持", "没有 AppKey 时百度网盘显示即将支持")
        pop()
        push(Route.Settings("sync-webdav")); waitText("应用密码", "WebDAV 设置页"); waitText("先填好账号和应用密码", "WebDAV 主按钮"); pop()
        push(Route.Settings("sync-gdrive")); waitText("登录 Google 账号", "Drive 设置页"); pop()
        push(Route.Settings("sync-baidu")); waitText("百度网盘", "百度网盘设置页"); pop()
        push(Route.Settings("ai")); waitText("新对话默认", "讲题助手：新对话默认"); waitText("个渠道", "渠道计数"); waitText("沿用上次", "分段切换"); pop()
        val chId = app.repo.newChannel()
        push(Route.Channel(chId)); waitText("获取模型列表", "渠道编辑页"); waitText("DeepSeek", "常用地址预设"); waitText("先选一个模型", "渠道主按钮"); pop()
        compose.activityRule.scenario.onActivity { it.nav.tab = Tabs.ME }; compose.waitForIdle()
        waitText("开启同步", "「我的」没开同步时的主按钮")
        compose.activityRule.scenario.onActivity { it.nav.tab = 0 }; compose.waitForIdle()
        push(Route.Edit(null, camera = true)); pop()
        push(Route.Detail(qid, chat = true, autoAsk = false)); waitText("已带上", "对话 sheet 显示带了什么"); pop()
        cycleTabs("v020")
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
