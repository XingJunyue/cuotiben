package app.cuotiben

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.assist.AppTools
import app.cuotiben.data.Codec
import app.cuotiben.data.Db
import app.cuotiben.data.Draft
import app.cuotiben.data.Question
import app.cuotiben.data.Subjects
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 0.5.3 每科独立题号：新题/换科目取号、删除不回收、升级重排、同步撞号重算、编解码、助手引用、笔记本提示词。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SubjectNoTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()

    @Test fun eachSubjectCountsFromOne() = runBlocking {
        val repo = app.repo
        repo.completeSubjectSetup(listOf("高等数学", "线性代数"))
        val a = repo.save(Draft(subject = "高等数学", text = "a"))
        val b = repo.save(Draft(subject = "高等数学", text = "b"))
        val c = repo.save(Draft(subject = "线性代数", text = "c"))
        val d = repo.save(Draft(subject = "高等数学", text = "d"))
        assertEquals(listOf(1, 2, 1, 3), listOf(a, b, c, d).map { it.serial })
        // 同一科里改内容不动号
        assertEquals(2, repo.save(Draft(id = b.id, subject = "高等数学", subjectId = b.subjectId, text = "b2")).serial)
        // 换科目：取新科目的下一个号
        repo.setQuestionSubject(a.id, repo.subjectByName("线性代数")!!)
        assertEquals(2, repo.dao.get(a.id)!!.serial)
        // 删除不回收号
        repo.delete(d.id)
        assertEquals(4, repo.save(Draft(subject = "高等数学", text = "e")).serial)
        assertEquals("线性代数 No. 2", repo.dao.get(a.id)!!.ref)
    }

    @Test fun renumberByRecordTimeOnUpgradeAndConflict() = runBlocking {
        val repo = app.repo
        repo.completeSubjectSetup(listOf("高等数学", "线性代数"))
        val math = repo.subjectByName("高等数学")!!.id; val la = repo.subjectByName("线性代数")!!.id
        fun q(id: String, sid: String, at: Long, no: Int, deleted: Boolean = false) =
            Question(id = id, serial = no, subject = if (sid == math) "高等数学" else "线性代数", subjectId = sid, createdAt = at, updatedAt = at, deleted = deleted, dirty = false)
        // 升级后：全是 0（旧全局号进了 legacySerial）
        repo.dao.upsertAll(listOf(q("m3", math, 300, 0), q("m1", math, 100, 0), q("l1", la, 150, 0), q("m2", math, 200, 0), q("gone", math, 50, 0, deleted = true)))
        repo.renumber()
        assertEquals(listOf(1, 2, 3), listOf("m1", "m2", "m3").map { repo.dao.get(it)!!.serial })
        assertEquals(1, repo.dao.get("l1")!!.serial)
        assertEquals("已删的不参与", 0, repo.dao.get("gone")!!.serial)
        assertTrue("重排后要同步上去", repo.dao.get("m1")!!.dirty)
        // 两台手机离线各记了一道 No. 4：这一科按记录时间重算（两边算出来一样）
        repo.dao.upsertAll(listOf(q("x", math, 400, 4), q("y", math, 350, 4)))
        repo.renumber()
        assertEquals(listOf(1, 2, 3, 4, 5), listOf("m1", "m2", "m3", "y", "x").map { repo.dao.get(it)!!.serial })
        // 没问题的科目不动
        assertEquals(0, repo.renumber())
    }

    @Test fun migration3to4KeepsOldNumberAsLegacy() = runBlocking {
        val name = "migr34.db"
        app.deleteDatabase(name)
        val f = app.getDatabasePath(name).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(f, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `questions` (`id` TEXT NOT NULL, `serial` INTEGER NOT NULL, `subject` TEXT NOT NULL, `subjectId` TEXT NOT NULL DEFAULT '', `text` TEXT NOT NULL, `hasImage` INTEGER NOT NULL, `imageDriveId` TEXT, `imageUploaded` INTEGER NOT NULL, `wrongAnswer` TEXT NOT NULL, `correctAnswer` TEXT NOT NULL, `note` TEXT NOT NULL, `tags` TEXT NOT NULL, `knowledge` TEXT NOT NULL, `assistant` TEXT NOT NULL, `similar` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `dirty` INTEGER NOT NULL, `driveFileId` TEXT, `notebookPending` INTEGER NOT NULL, `notebookSource` TEXT, `state` INTEGER NOT NULL, `stability` REAL NOT NULL, `difficulty` REAL NOT NULL, `due` INTEGER NOT NULL, `lastReview` INTEGER NOT NULL, `reps` INTEGER NOT NULL, `lapses` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_questions_due` ON `questions` (`due`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_questions_subject` ON `questions` (`subject`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `reviews` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `questionId` TEXT NOT NULL, `rating` INTEGER NOT NULL, `at` INTEGER NOT NULL, `elapsedDays` REAL NOT NULL, `intervalMs` INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_reviews_questionId` ON `reviews` (`questionId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_reviews_at` ON `reviews` (`at`)")
            db.execSQL("INSERT INTO questions VALUES ('q7', 7, '数学', 's1', '题', 0, NULL, 0, '', '', '', '', '', '', '', 1, 1, 0, 0, NULL, 0, NULL, 0, 0.0, 0.0, 1, 0, 0, 0)")
            db.version = 2
        }
        val room = Room.databaseBuilder(app, Db::class.java, name).addMigrations(*Db.ALL_MIGRATIONS).build()
        val q = room.dao().get("q7")!!
        assertEquals(7, q.legacySerial); assertEquals(0, q.serial); assertFalse(q.aiAnswer)
        room.close()
    }

    @Test fun codecCarriesSubjectNumber() {
        val src = Question(id = "a", serial = 3, subject = "高等数学", subjectId = "s1", legacySerial = 12, aiAnswer = true, correctAnswer = "1", createdAt = 1, updatedAt = 2)
        val o = JSONObject(Codec.toJson(src, emptyList()).toString())
        assertEquals(3, o.getInt("sno"))
        val back = Codec.decode(o, null).q
        assertEquals(3, back.serial); assertEquals(12, back.legacySerial); assertTrue(back.aiAnswer)
        // 0.5.2 写的文件：serial 是全局号 → 记成旧号；本机同一科已有号就沿用，否则留 0 等重排
        val old = JSONObject(o.toString()).apply { remove("sno"); remove("legacySerial"); remove("aiAnswer"); put("serial", 12) }
        Codec.decode(old, null).q.let { assertEquals(0, it.serial); assertEquals(12, it.legacySerial); assertFalse(it.aiAnswer) }
        assertEquals(5, Codec.decode(old, src.copy(serial = 5)).q.serial)
        assertEquals(0, Codec.decode(old, src.copy(serial = 5, subjectId = "other")).q.serial)
    }

    @Test fun assistantRefsNeedSubjectWhenNumbersRepeat() {
        val subs = Subjects.add(Subjects.add(emptyList(), "高等数学").first, "线性代数").first
        val m = subs[0]; val l = subs[1]
        val all = listOf(
            Question(id = "aaaaaaaa-1111", serial = 1, subject = m.name, subjectId = m.id, createdAt = 1, updatedAt = 1),
            Question(id = "bbbbbbbb-2222", serial = 1, subject = l.name, subjectId = l.id, createdAt = 2, updatedAt = 2),
            Question(id = "cccccccc-3333", serial = 2, subject = m.name, subjectId = m.id, createdAt = 3, updatedAt = 3),
        )
        assertEquals("bbbbbbbb-2222", AppTools.resolveRef("线性代数 No. 1", all, subs, null).q!!.id)
        assertEquals("简称也行", "bbbbbbbb-2222", AppTools.resolveRef("线代 1", all, subs, null).q!!.id)
        assertEquals("aaaaaaaa-1111", AppTools.resolveRef("高等数学 No.1", all, subs, null).q!!.id)
        // 只写数字：跨科重号 → 歧义；有当前科目就用它；只有一道就是它
        AppTools.resolveRef(1, all, subs, null).let { assertNull(it.q); assertEquals(2, it.ambiguous.size) }
        assertEquals("bbbbbbbb-2222", AppTools.resolveRef(1, all, subs, l.id).q!!.id)
        assertEquals("cccccccc-3333", AppTools.resolveRef("No. 2", all, subs, null).q!!.id)
        // 题目 id / id 前 8 位
        assertEquals("cccccccc-3333", AppTools.resolveRef("cccccccc", all, subs, null).q!!.id)
        assertNull(AppTools.resolveRef("线性代数 No. 9", all, subs, null).q)
        assertTrue(AppTools.ambiguousMsg(1, listOf(all[0], all[1])).contains("高等数学 No. 1"))
    }

    @Test fun notebookPromptMapsOldNumbers() {
        val repo = app.repo
        val q = Question(id = "abcdef12-3456", serial = 2, subject = "高等数学", subjectId = "s1", legacySerial = 9, notebookSource = "notebooks/n/sources/s",
            text = "t", createdAt = 1, updatedAt = 1)
        val p = repo.askPrompt(q)
        assertTrue(p, p.contains("No. 2  高等数学") && p.contains("No. 9  高等数学") && p.contains("abcdef12"))
        // 没传过笔记本（或号没变）就不提旧号
        assertFalse(repo.askPrompt(q.copy(notebookSource = null)).contains("No. 9"))
    }
}
