package app.cuotiben

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import app.cuotiben.data.*
import app.cuotiben.fsrs.Fsrs
import app.cuotiben.sync.AiClient
import app.cuotiben.widget.CuotiWidget
import app.cuotiben.fsrs.Rating
import app.cuotiben.ui.components.Rich
import app.cuotiben.ui.screens.CropMath
import app.cuotiben.widget.WidgetData
import app.cuotiben.widget.widgetExamLine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** 0.2.0 新功能：数据库 2→3 迁移、多图/错因/归档/对话的编解码、自动归档、多场考试、搜索筛选、裁剪数学、识字填栏、公式检测、对话消息组装、小组件、分享图片、每小时同步。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class FeatureTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()
    private val day = Fsrs.DAY

    private fun q(id: String, subject: String = "高等数学", text: String = "题", created: Long = 1000L, archived: Boolean = false, tags: String = "", cause: String = "", due: Long = 0L) =
        Question(id = id, serial = id.hashCode() and 0xff, subject = subject, text = text, createdAt = created, updatedAt = created, archived = archived, tags = tags, errorCause = cause, due = due)

    @Test fun roomMigration2to3KeepsDataAndAddsChat() = runBlocking {
        val name = "migr23.db"
        app.deleteDatabase(name)
        val f = app.getDatabasePath(name).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(f, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `questions` (`id` TEXT NOT NULL, `serial` INTEGER NOT NULL, `subject` TEXT NOT NULL, `subjectId` TEXT NOT NULL DEFAULT '', `text` TEXT NOT NULL, `hasImage` INTEGER NOT NULL, `imageDriveId` TEXT, `imageUploaded` INTEGER NOT NULL, `wrongAnswer` TEXT NOT NULL, `correctAnswer` TEXT NOT NULL, `note` TEXT NOT NULL, `tags` TEXT NOT NULL, `knowledge` TEXT NOT NULL, `assistant` TEXT NOT NULL, `similar` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `dirty` INTEGER NOT NULL, `driveFileId` TEXT, `notebookPending` INTEGER NOT NULL, `notebookSource` TEXT, `state` INTEGER NOT NULL, `stability` REAL NOT NULL, `difficulty` REAL NOT NULL, `due` INTEGER NOT NULL, `lastReview` INTEGER NOT NULL, `reps` INTEGER NOT NULL, `lapses` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_questions_due` ON `questions` (`due`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_questions_subject` ON `questions` (`subject`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `reviews` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `questionId` TEXT NOT NULL, `rating` INTEGER NOT NULL, `at` INTEGER NOT NULL, `elapsedDays` REAL NOT NULL, `intervalMs` INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_reviews_questionId` ON `reviews` (`questionId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_reviews_at` ON `reviews` (`at`)")
            // 一道带旧版单图的题
            db.execSQL("INSERT INTO questions VALUES ('q1', 1, '数学', 's1', '题', 1, 'drv-1', 1, '', '', '', '', '', '', '', 1, 1, 0, 0, NULL, 0, NULL, 0, 0.0, 0.0, 1, 0, 0, 0)")
            db.version = 2
        }
        val room = Room.databaseBuilder(app, Db::class.java, name).addMigrations(Db.MIGRATION_1_2, Db.MIGRATION_2_3).build()
        val q = room.dao().get("q1")!!
        assertEquals("", q.errorCause); assertFalse(q.archived); assertEquals(0, q.correctStreak); assertEquals("", q.images)
        // 旧单图读成一张「题干」图，文件名主体 = 题目 id
        assertEquals(listOf(QImage("q1", QImage.Q, "drv-1", true)), q.imageList)
        room.dao().insertChat(ChatMsg(questionId = "q1", role = "user", content = "为什么？", at = 5))
        assertEquals(1, room.dao().chatFor("q1").size)
        room.close()
    }

    @Test fun codecRoundTripAndLegacy() {
        val imgs = listOf(QImage("a_1", QImage.Q, "d1", true), QImage("a_2", QImage.ANS, null, false))
        val src = q("a").copy(images = QImage.encode(imgs), hasImage = true, errorCause = "计算失误,粗心", archived = true, correctStreak = 4, updatedAt = 99)
        val chat = listOf(ChatMsg(questionId = "a", role = "user", content = "讲讲", at = 1, kind = "explain"), ChatMsg(questionId = "a", role = "assistant", content = "\$x^2\$", at = 2))
        val o = Codec.toJson(src, emptyList(), chat)
        assertEquals(2, o.getInt("v"))
        assertEquals("d1", o.getString("imageDriveId")) // 旧客户端看到封面图
        val dec = Codec.decode(JSONObject(o.toString()), null)
        assertEquals(listOf("a_1", "a_2"), dec.q.imageList.map { it.key })
        assertEquals(QImage.ANS, dec.q.imageList[1].group)
        assertFalse(dec.q.imageList[1].uploaded)
        assertEquals(listOf("计算失误", "粗心"), dec.q.causeList)
        assertTrue(dec.q.archived); assertEquals(4, dec.q.correctStreak)
        assertEquals(listOf("讲讲", "\$x^2\$"), dec.chat!!.map { it.content })
        assertEquals("explain", dec.chat!![0].kind)
        // v1（0.1.x）文件：单图、没有对话字段
        val v1 = JSONObject().put("v", 1).put("id", "b").put("subject", "物理").put("hasImage", true).put("imageDriveId", "dx").put("createdAt", 1).put("updatedAt", 2)
        val d1 = Codec.decode(v1, null)
        assertNull("旧文件不应清空本地对话", d1.chat)
        assertEquals(listOf(QImage("b", QImage.Q, "dx", true)), d1.q.imageList)
    }

    @Test fun autoArchiveAfterStreakAndManualUnarchive() = runBlocking {
        val repo = app.repo
        repo.prefs.archiveAfter = 2
        val id = repo.save(Draft(subject = "高等数学", text = "求极限")).id
        repo.review(id, Rating.Good)
        assertFalse(repo.dao.get(id)!!.archived)
        repo.review(id, Rating.Hard) // 不算答对：清零
        assertEquals(0, repo.dao.get(id)!!.correctStreak)
        repo.review(id, Rating.Good); repo.review(id, Rating.Easy)
        val a = repo.dao.get(id)!!
        assertTrue("连续答对 2 次应自动归档", a.archived)
        assertEquals(0, repo.dao.dueCount(Long.MAX_VALUE))
        assertTrue(repo.activeQuestions.first().none { it.id == id })
        repo.setArchived(id, false)
        repo.dao.get(id)!!.let { assertFalse(it.archived); assertEquals(0, it.correctStreak) }
        repo.prefs.archiveAfter = 0
        repeat(5) { repo.review(id, Rating.Good) }
        assertFalse("阈值 0 = 不自动归档", repo.dao.get(id)!!.archived)
    }

    @Test fun saveMultiImagesAndCauses() = runBlocking {
        val repo = app.repo
        fun jpeg(name: String): Uri {
            val f = File(app.cacheDir, name)
            val b = android.graphics.Bitmap.createBitmap(64, 48, android.graphics.Bitmap.Config.ARGB_8888)
            f.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
            return Uri.fromFile(f)
        }
        val q = repo.save(Draft(subject = "线性代数", text = "求特征值", errorCause = "计算失误，不存在的错因",
            addImages = listOf(QImage.Q to jpeg("a.jpg"), QImage.MINE to jpeg("b.jpg"), QImage.ANS to jpeg("c.jpg"))))
        assertEquals(listOf("计算失误"), q.causeList)
        assertEquals(listOf(QImage.Q, QImage.MINE, QImage.ANS), q.imageList.map { it.group })
        assertTrue(q.hasImage)
        q.imageList.forEach { assertTrue("待上传原图", repo.images.pendingFile(it.key).exists()) }
        // 编辑：去掉「我的解法」那张
        val keep = q.imageList.filter { it.group != QImage.MINE }
        val removedKey = q.imageList.first { it.group == QImage.MINE }.key
        val q2 = repo.save(Draft(id = q.id, subject = "线性代数", text = q.text, errorCause = q.errorCause, keepImages = keep))
        assertEquals(2, q2.imageList.size)
        assertFalse(repo.images.pendingFile(removedKey).exists())
        // 错因进入弱点分析
        val g = Analysis.groups(listOf(q2), emptyMap(), Dim.Cause)
        assertEquals("计算失误", g.single().key)
    }

    @Test fun legacyExamMigratesAndPlanOrdersNearestFirst() {
        val sp = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val sod = Analysis.startOfDay(now)
        sp.edit().clear().putBoolean("examOn", true).putLong("examDate", sod + 10 * day).putString("examName", "期末").putString("examSubjects", "高等数学").putLong("examStart", now - day).commit()
        val p = Prefs(app)
        assertEquals(1, p.exams.size)
        assertEquals("期末", p.exams[0].name); assertEquals(listOf("高等数学"), p.exams[0].subjects)
        // 第二次打开不重复迁移
        assertEquals(1, Prefs(app).exams.size)

        val near = Exam("n", "线代小测", sod + 2 * day, listOf("线性代数"), now - day)
        val far = Exam("f", "高数期末", sod + 20 * day, listOf("高等数学"), now - day)
        val past = Exam("p", "上周", sod - 3 * day, emptyList(), now - 30 * day)
        val qs = (1..6).map { q("m$it", "高等数学", due = now + 5 * day) } + (1..4).map { q("l$it", "线性代数", due = now + 5 * day) } + q("x", "线性代数", archived = true)
        val plan = Analysis.examPlan(listOf(far, past, near), qs.filter { !it.archived }, emptyList(), now)!!
        assertEquals("最近一场排第一", "线代小测", plan.exam.name)
        assertEquals(2, plan.daysLeft); assertEquals(2, plan.upcoming)
        // 线代：4 题 / 2 天 = 2；高数：6 题 / 20 天 = 1 → 先 2 道线代再 1 道高数
        assertEquals(listOf("线性代数", "线性代数", "高等数学"), plan.queue.map { it.subject })
        assertEquals(3, plan.target)
        assertNull("全部考完 → 没有计划", Analysis.examPlan(listOf(past), qs, emptyList(), now))
        assertEquals(listOf("n", "f"), Analysis.upcomingExams(listOf(far, past, near), now).map { it.id })
    }

    /** 0.5.1 bug：每场考试只算它选的科目。两科各有题：无机化学的考试不该算上高数的题。 */
    @Test fun examCountsOnlyItsOwnSubjects() {
        val now = System.currentTimeMillis()
        val sod = Analysis.startOfDay(now)
        val chem = Exam("c", "无机化学期末", sod + 18 * day, listOf("无机化学"), now - day)
        val math = Exam("m", "高数期末", sod + 30 * day, listOf("高等数学"), now - day)
        val noSubj = Exam("x", "旧考试", sod + 40 * day, emptyList(), now - day)
        // 高数 3 道（都已到期）、化学 2 道（没到期、考前没过）
        val qs = (1..3).map { q("m$it", "高等数学", due = now - 1000) } + (1..2).map { q("c$it", "无机化学", due = now + 5 * day) }
        val logs = listOf(ReviewLog(questionId = "c1", rating = 3, at = now, elapsedDays = 0.0, intervalMs = day))

        val pc = Analysis.planFor(chem, qs, logs, now)
        assertEquals(2, pc.pool)
        assertTrue("化学考试的队列里不能有高数题", pc.queue.all { it.subject == "无机化学" })
        assertEquals(1, pc.done)
        assertEquals("今天已过 c1，考前还剩 1 道（和配额同一口径）", 1, pc.unseen)
        assertEquals(pc.done + pc.queue.size, pc.target)

        val pm = Analysis.planFor(math, qs, logs, now)
        assertEquals(3, pm.pool); assertEquals(0, pm.done)
        assertTrue(pm.queue.all { it.subject == "高等数学" }); assertEquals(3, pm.queue.size)

        // 该科没题：池子为空，没有进度
        val empty = Analysis.planFor(chem, qs.filter { it.subject != "无机化学" }, emptyList(), now)
        assertEquals(0, empty.pool); assertEquals(0, empty.target); assertTrue(empty.queue.isEmpty())
        // 没选科目：不再当成「全部科目」
        assertEquals(0, Analysis.planFor(noSubj, qs, logs, now).pool)

        val plans = Analysis.examPlans(listOf(math, noSubj, chem), qs, logs, now)
        assertEquals(listOf("c", "m", "x"), plans.map { it.exam.id })
        val merged = Analysis.examPlan(listOf(math, noSubj, chem), qs, logs, now)!!
        assertEquals("最近一场", "无机化学期末", merged.exam.name)
        assertEquals((pc.queue + pm.queue).map { it.id }.distinct(), merged.queue.map { it.id })
        assertEquals(5, merged.pool)
    }

    @Test fun searchAndFilter() {
        val now = 100 * day
        val qs = listOf(
            q("1", "高等数学", "求极限 lim x→0", created = now - day, tags = "期中", cause = "计算失误"),
            q("2", "线性代数", "求矩阵特征值", created = now - 40 * day, cause = "概念不清"),
            q("3", "高等数学", "定积分换元", created = now - 2 * day, archived = true),
        )
        assertEquals(listOf("1", "2"), QFilter().apply(qs, now).map { it.id })
        assertEquals(listOf("2"), QFilter(query = "特征值").apply(qs, now).map { it.id })
        assertEquals(listOf("1"), QFilter(query = "极限 期中").apply(qs, now).map { it.id })
        assertEquals(listOf("1"), QFilter(subject = "高等数学").apply(qs, now).map { it.id })
        assertEquals(listOf("1"), QFilter(causes = setOf("计算失误")).apply(qs, now).map { it.id })
        assertEquals(listOf("1"), QFilter(tags = setOf("期中")).apply(qs, now).map { it.id })
        assertEquals(listOf("1"), QFilter(days = 7).apply(qs, now).map { it.id })
        assertEquals(listOf("2"), QFilter(days = -30).apply(qs, now).map { it.id })
        assertEquals(listOf("3"), QFilter(status = 1).apply(qs, now).map { it.id })
        assertEquals(3, QFilter(status = 2).apply(qs, now).size)
        assertEquals(2, QFilter(causes = setOf("粗心"), status = 1).sheetCount)
    }

    @Test fun cropMath() {
        var r = Rect(0.1f, 0.1f, 0.9f, 0.9f)
        assertEquals(0, CropMath.pick(r, Offset(0.11f, 0.12f), 0.05f, 0.05f))
        assertEquals(2, CropMath.pick(r, Offset(0.9f, 0.88f), 0.05f, 0.05f))
        assertEquals(4, CropMath.pick(r, Offset(0.5f, 0.5f), 0.05f, 0.05f))
        assertEquals(-1, CropMath.pick(r, Offset(0.02f, 0.5f), 0.05f, 0.05f))
        r = CropMath.drag(r, 0, -0.5f, -0.5f)
        assertEquals(0f, r.left); assertEquals(0f, r.top)
        r = CropMath.drag(r, 2, -2f, -2f) // 不能缩没
        assertEquals(CropMath.MIN, r.width, 1e-5f)
        r = CropMath.drag(Rect(0.2f, 0.2f, 0.6f, 0.6f), 4, 1f, 1f) // 移动不出界
        assertEquals(1f, r.right, 1e-5f); assertEquals(1f, r.bottom, 1e-5f)
        val px = CropMath.pixels(Rect(0f, 0f, 1f, 1f), 100, 50)
        assertEquals(100, px.width()); assertEquals(50, px.height())
    }

    @Test fun richDetection() {
        assertTrue(Rich.needs("设 \$x^2 = 1\$"))
        assertTrue(Rich.needs("\$\$\\int_0^1 x dx\$\$"))
        assertTrue(Rich.needs("由 \\(a<b\\) 得"))
        assertTrue(Rich.needs("\\[ \\sum i \\]"))
        assertTrue(Rich.needs("**思路**：先换元"))
        assertTrue(Rich.needs("1. 第一步\n2. 第二步"))
        assertFalse(Rich.needs("x = 2，所以答案是 4"))
        assertFalse(Rich.needs("花了 5 元"))
        assertTrue(app.assets.list("rich")!!.toList().containsAll(listOf("index.html", "katex.min.js", "katex.min.css", "marked.min.js", "render.js")))
    }

    @Test fun chatMessagesCarryQuestionAndImages() {
        val q = q("c", "高等数学", "求 \$\\lim_{x\\to0} \\frac{\\sin x}{x}\$").copy(wrongAnswer = "0", correctAnswer = "1", errorCause = "概念不清",
            images = QImage.encode(listOf(QImage("c_1", QImage.Q), QImage("c_2", QImage.MINE))), hasImage = true)
        val hist = listOf(
            ChatMsg(questionId = "c", role = "user", content = "讲讲这道题", at = 1, kind = Repo.CHAT_EXPLAIN),
            ChatMsg(questionId = "c", role = "assistant", content = "想一想：……", at = 2),
            ChatMsg(questionId = "c", role = "user", content = "换种讲法", at = 3, kind = Repo.CHAT_REPHRASE),
        )
        val arr = Repo.chatMessages(q, hist, listOf("AAA", "BBB"))
        assertEquals(4, arr.length())
        val sys = arr.getJSONObject(0)
        assertEquals("system", sys.getString("role"))
        val s = sys.getString("content")
        assertTrue(s.contains("学生的错误答案：0")); assertTrue(s.contains("标准答案：1")); assertTrue(s.contains("概念不清"))
        assertTrue(s.contains("想一想")); assertTrue(s.contains("附图依次为：题干、我的解法"))
        assertFalse("不得出现产品名", s.contains("Gemini"))
        val first = arr.getJSONObject(1).get("content") as JSONArray
        assertEquals(3, first.length()) // 文字 + 2 张图
        assertTrue(first.getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/jpeg;base64,AAA"))
        assertEquals("assistant", arr.getJSONObject(2).getString("role"))
        val last = arr.getJSONObject(3).getString("content")
        assertTrue(last.startsWith("换种讲法")); assertTrue(last.contains("换一种讲法"))
        // 不看图：第一条是纯文字
        assertTrue(Repo.chatMessages(q, hist, emptyList()).getJSONObject(1).get("content") is String)
        // SSE 片段解析
        assertEquals("你好", AiClient.pieceOf(JSONObject("{\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}")))
        assertEquals("", AiClient.pieceOf(JSONObject("{\"choices\":[{\"delta\":{\"content\":null}}]}")))
        assertEquals("整段", AiClient.pieceOf(JSONObject("{\"choices\":[{\"message\":{\"content\":\"整段\"}}]}")))
    }

    @Test fun widgetData() = runBlocking {
        assertEquals("高数期末 · 还有 5 天", widgetExamLine(WidgetData(3, "高数期末", 5)))
        assertEquals("高数期末 · 今天考试", widgetExamLine(WidgetData(3, "高数期末", 0)))
        assertNull(widgetExamLine(WidgetData(0, null, null)))
        assertEquals("高数期末 · 还有 5 天 · 今日 2 题", widgetExamLine(WidgetData(3, "高数期末", 5, 2)))
        assertEquals("高数期末 · 还有 5 天", widgetExamLine(WidgetData(3, "高数期末", 5, 0)))
        val repo = app.repo
        repo.saveExam(Exam("w", "物理期中", Analysis.startOfDay(System.currentTimeMillis()) + 4 * day, emptyList(), System.currentTimeMillis()))
        repo.save(Draft(subject = "大学物理", text = "受力分析"))
        val d = CuotiWidget.load(app)
        assertEquals(1, d.due); assertEquals("物理期中", d.examName); assertEquals(4, d.examDays)
    }

    @Test fun shareImagesOpensCaptureFlow() {
        val f = File(app.cacheDir, "shot.png").apply { writeBytes(ByteArray(64) { it.toByte() }) }
        val i = Intent(app, ShareActivity::class.java).setAction(Intent.ACTION_SEND_MULTIPLE).setType("image/png")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(Uri.fromFile(f), Uri.fromFile(f)))
        val sc = androidx.test.core.app.ActivityScenario.launch<ShareActivity>(i)
        Thread.sleep(300); shadowOf(android.os.Looper.getMainLooper()).idle()
        val started = shadowOf(app).nextStartedActivity
        assertNotNull("应打开录题流程", started)
        assertEquals(MainActivity::class.java.name, started.component?.className)
        val paths = started.getStringArrayListExtra(MainActivity.EXTRA_SHARED_IMAGES)!!
        assertEquals(2, paths.size)
        assertTrue(paths.all { File(it).exists() })
        sc.close()
    }

    @Test fun hourlySyncOnlyWhenSignedIn() {
        val wm = WorkManager.getInstance(app)
        assertTrue("没登录不排", wm.getWorkInfosForUniqueWork(Repo.HOURLY_SYNC).get().isEmpty())
        Repo.scheduleHourlySync(app) // 登录成功时调用
        val infos = wm.getWorkInfosForUniqueWork(Repo.HOURLY_SYNC).get()
        assertEquals(1, infos.size)
        assertFalse(infos[0].state.isFinished)
        wm.cancelUniqueWork(Repo.HOURLY_SYNC).result.get() // 退出登录时调用的就是这个
        assertTrue(wm.getWorkInfosForUniqueWork(Repo.HOURLY_SYNC).get().all { it.state.isFinished })
    }
}
