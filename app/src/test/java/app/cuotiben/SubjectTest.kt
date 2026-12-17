package app.cuotiben

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.room.Room
import app.cuotiben.data.Db
import app.cuotiben.data.Draft
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import app.cuotiben.data.Subjects
import app.cuotiben.ui.components.Art
import app.cuotiben.ui.theme.DarkHatch
import app.cuotiben.ui.theme.LightHatch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 科目：增删改排、改名保留笔记本映射、按 id 归属、任意名字的颜色/线描、老用户迁移、数据库 1→2 迁移、AI 归类 JSON 解析。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SubjectTest {
    private fun waitInit(repo: Repo) {
        val t0 = System.currentTimeMillis()
        while (!repo.subjectsInitDone && System.currentTimeMillis() - t0 < 10_000) Thread.sleep(20)
        assertTrue("科目初始化超时", repo.subjectsInitDone)
    }

    @Test fun subjectCrudAndNotebookKeyedById() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<CuotiApp>()
        val repo = app.repo
        waitInit(repo)
        assertTrue("全新安装应显示课程勾选", repo.subjectsNeedSetup)
        assertTrue(repo.subjects.isEmpty())

        repo.completeSubjectSetup(listOf("高等数学", "线性代数", "其他"))
        assertFalse(repo.subjectsNeedSetup)
        assertEquals(listOf("高等数学", "线性代数", "其他"), repo.subjects.map { it.name })

        // 增：重名/空名拒绝
        val phys = repo.addSubject("大学物理")!!
        assertNull(repo.addSubject("  大学物理 "))
        assertNull(repo.addSubject("   "))
        assertEquals(4, repo.subjects.size)

        // 排序
        repo.moveSubject(phys.id, -1)
        assertEquals(listOf("高等数学", "线性代数", "大学物理", "其他"), repo.subjects.map { it.name })
        repo.moveSubject(repo.subjects.first().id, -1) // 已在最上面：不动
        repo.moveSubject(repo.subjects.last().id, 1)   // 已在最下面：不动
        assertEquals(listOf("高等数学", "线性代数", "大学物理", "其他"), repo.subjects.map { it.name })

        // 题目按 id 归属；默认科目 = 上次用过的
        val la = repo.subjectByName("线性代数")!!
        val q = repo.save(Draft(subjectId = la.id, text = "求矩阵 A 的特征值"))
        assertEquals(la.id, q.subjectId); assertEquals("线性代数", q.subject)
        assertEquals(la.id, repo.defaultSubject()!!.id)

        // 改名：id 不变，笔记本映射不变，题目显示名跟着改
        repo.prefs.notebookMap = JSONObject().put(la.id, "notebooks/nb-la").toString()
        val url = repo.notebookUrl(la.id)
        assertNotNull(url)
        assertTrue(repo.renameSubject(la.id, "线代"))
        assertFalse("重名应拒绝", repo.renameSubject(la.id, "高等数学"))
        assertFalse("空名应拒绝", repo.renameSubject(la.id, "  "))
        assertEquals(la.id, repo.subjectByName("线代")!!.id)
        assertEquals(url, repo.notebookUrl(la.id))
        repo.dao.get(q.id)!!.let { assertEquals("线代", it.subject); assertEquals(la.id, it.subjectId); assertTrue(it.dirty) }

        // 新科目：没有笔记本，用到时才建（懒）
        assertNull(repo.notebookUrl(phys.id))
        // 再建一门叫旧名字的：拿到新的 id，不会抢走改了名的那门的笔记本
        val again = repo.addSubject("线性代数")!!
        assertNotEquals(la.id, again.id)
        assertNull(repo.notebookUrl(again.id))

        // 删：有题且没给去处 → 不删
        assertEquals(1, repo.subjectCount(la.id))
        assertFalse(repo.deleteSubject(la.id))
        assertNotNull(repo.subjectById(la.id))
        // 有题 → 移到大学物理再删
        assertTrue(repo.deleteSubject(la.id, phys.id))
        assertNull(repo.subjectById(la.id))
        repo.dao.get(q.id)!!.let { assertEquals(phys.id, it.subjectId); assertEquals("大学物理", it.subject) }
        assertEquals(1, repo.subjectCount(phys.id))
        // 空科目直接删
        assertTrue(repo.deleteSubject(again.id))
        assertNull(repo.subjectById(again.id))

        // 按名字保存：没有就自动新建
        val q4 = repo.save(Draft(subject = "复变函数", text = "留数定理"))
        assertEquals("复变函数", repo.subjectById(q4.subjectId)!!.name)
        assertEquals(listOf("高等数学", "大学物理", "其他", "复变函数"), repo.subjects.map { it.name })
    }

    @Test fun arbitraryNameColoursAndArt() {
        for (pal in listOf(LightHatch, DarkHatch)) {
            val size = pal.plates.size + 1
            val names = Subjects.universityPresets + listOf("复变函数", "数据结构", "Organic Chemistry", "🎵 乐理", "", " 高等数学 ", "课".repeat(300), "数学", "历史")
            for (n in names) {
                val i = Subjects.plateIndex(n, size)
                assertTrue("$n -> $i", i in 0 until size)
                assertEquals("同名必须同色", i, Subjects.plateIndex(n, size))
                Subjects.art(n) // 不抛异常
            }
            assertEquals(Subjects.plateIndex("高等数学", size), Subjects.plateIndex(" 高等数学 ", size))
            assertTrue("任意名字应分散到多种颜色", (1..60).map { Subjects.plateIndex("课程$it", size) }.toSet().size >= 5)
        }
        // 小调色板也不越界
        for (n in Subjects.universityPresets) assertTrue(Subjects.plateIndex(n, 3) in 0 until 3)
        // 稳定哈希：FNV-1a 标准向量（与 JVM、进程、设备无关）
        assertEquals(0x811C9DC5.toInt(), Subjects.stableHash(""))
        assertEquals(0xE40C292C.toInt(), Subjects.stableHash("a"))
        assertEquals(0xBF9CF968.toInt(), Subjects.stableHash("foobar"))
        // 线描按关键词
        assertEquals(Art.Ruler, Subjects.art("线性代数"))
        assertEquals(Art.Ruler, Subjects.art("概率论与数理统计"))
        assertEquals(Art.Atom, Subjects.art("大学物理"))
        assertEquals(Art.Book, Subjects.art("大学英语"))
        assertEquals(Art.Scroll, Subjects.art("思政"))
        assertEquals(Art.Pencil, Subjects.art("程序设计"))
        // 同名迁移得到同一个 id（两台设备各自迁移不会分叉）
        assertEquals(Subjects.idFor("数学", emptyList()), Subjects.idFor("数学", emptyList()))
    }

    @Test fun legacyInstallKeepsSubjectsAndNotebookMap() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<CuotiApp>()
        waitInit(app.repo)
        // 模拟 0.1.3 的数据：题目只有学科名，笔记本按学科名映射，科目列表未初始化
        val now = System.currentTimeMillis()
        listOf("物理" to 1, "数学" to 2, "自定义课" to 3, "数学" to 4).forEach { (s, n) ->
            app.repo.dao.upsert(Question(id = "old$n", serial = n, subject = s, text = "t$n", createdAt = now, updatedAt = now, due = now, dirty = false))
        }
        app.repo.prefs.subjectsJson = ""
        app.repo.prefs.subjectsSetupDone = false
        app.repo.prefs.notebookKeyedById = false
        app.repo.prefs.notebookMap = JSONObject().put("数学", "notebooks/nb-math").toString()
        app.repo.prefs.notebookMeta = JSONObject().put("数学", JSONObject().put("idx", 1).put("count", 3)).toString()

        val repo2 = Repo(app) // 相当于升级后第一次启动
        waitInit(repo2)
        assertFalse("老用户不应再弹课程勾选", repo2.subjectsNeedSetup)
        assertEquals(listOf("数学", "物理", "自定义课"), repo2.subjects.map { it.name })
        val math = repo2.subjectByName("数学")!!
        for (q in repo2.dao.all()) {
            assertEquals(q.subject, repo2.subjectById(q.subjectId)!!.name)
            assertFalse("补 id 不算修改", q.dirty)
        }
        assertEquals("https://notebook.google.com/notebook/nb-math", repo2.notebookUrl(math.id))
        assertEquals(3, JSONObject(repo2.prefs.notebookMeta).getJSONObject(math.id).getInt("count"))
        assertTrue(repo2.prefs.notebookKeyedById)
        repo2.db.close()
    }

    @Test fun roomMigration1to2() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<CuotiApp>()
        val name = "migr-test.db"
        ctx.deleteDatabase(name)
        val f = ctx.getDatabasePath(name).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(f, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `questions` (`id` TEXT NOT NULL, `serial` INTEGER NOT NULL, `subject` TEXT NOT NULL, `text` TEXT NOT NULL, `hasImage` INTEGER NOT NULL, `imageDriveId` TEXT, `imageUploaded` INTEGER NOT NULL, `wrongAnswer` TEXT NOT NULL, `correctAnswer` TEXT NOT NULL, `note` TEXT NOT NULL, `tags` TEXT NOT NULL, `knowledge` TEXT NOT NULL, `assistant` TEXT NOT NULL, `similar` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `dirty` INTEGER NOT NULL, `driveFileId` TEXT, `notebookPending` INTEGER NOT NULL, `notebookSource` TEXT, `state` INTEGER NOT NULL, `stability` REAL NOT NULL, `difficulty` REAL NOT NULL, `due` INTEGER NOT NULL, `lastReview` INTEGER NOT NULL, `reps` INTEGER NOT NULL, `lapses` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_questions_due` ON `questions` (`due`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_questions_subject` ON `questions` (`subject`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `reviews` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `questionId` TEXT NOT NULL, `rating` INTEGER NOT NULL, `at` INTEGER NOT NULL, `elapsedDays` REAL NOT NULL, `intervalMs` INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_reviews_questionId` ON `reviews` (`questionId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_reviews_at` ON `reviews` (`at`)")
            db.execSQL("INSERT INTO questions VALUES ('q1', 1, '数学', '题', 0, NULL, 0, '', '', '', '', '', '', '', 1, 1, 0, 0, NULL, 0, NULL, 0, 0.0, 0.0, 1, 0, 0, 0)")
            db.version = 1
        }
        val room = Room.databaseBuilder(ctx, Db::class.java, name).addMigrations(Db.MIGRATION_1_2, Db.MIGRATION_2_3).build()
        val all = room.dao().all()
        assertEquals(1, all.size)
        assertEquals("数学", all[0].subject)
        assertEquals("", all[0].subjectId)
        room.close()
    }

    @Test fun parseAiSuggestion() {
        val names = listOf("高等数学", "线性代数", "大学物理")
        Repo.parseSuggestion("```json\n{\"subject\":\"线性代数\",\"knowledge_points\":[\"特征值\",\"相似对角化\"]}\n```", names).let {
            assertEquals("线性代数", it.subject); assertEquals(listOf("特征值", "相似对角化"), it.knowledge); assertNull(it.newSubject)
        }
        Repo.parseSuggestion("{\"subject\":null,\"knowledge_points\":[],\"new_subject_suggestion\":\"复变函数\"}", names).let {
            assertNull(it.subject); assertEquals("复变函数", it.newSubject)
        }
        // 模型自己编了一个不在列表里的科目 → 当作新建建议
        Repo.parseSuggestion("{\"subject\":\"数据结构\",\"knowledge_points\":[\"二叉树\"]}", names).let {
            assertNull(it.subject); assertEquals("数据结构", it.newSubject)
        }
        // 宽松匹配
        Repo.parseSuggestion("{\"subject\":\"线性代数（矩阵）\"}", names).let { assertEquals("线性代数", it.subject) }
        assertThrows(IllegalArgumentException::class.java) { Repo.parseSuggestion("不知道", names) }
    }
}
