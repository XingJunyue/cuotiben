package app.cuotiben

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.ChatMsg
import app.cuotiben.data.FreeChat
import app.cuotiben.data.QImage
import app.cuotiben.data.Repo
import app.cuotiben.sync.DriveApi
import app.cuotiben.sync.DriveFile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * 「助手」栏的随手问跟着 Drive 同步和 JSON 备份走：重装/换手机后还在「最近的对话」里、能接着聊、能存成错题；
 * 删除和「存成错题」通过墓碑传到别的手机。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class FreeChatSyncTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()

    /** 内存里的 appDataFolder。 */
    class FakeDrive : DriveApi {
        class F(val name: String, var data: ByteArray, var updatedAt: Long)
        val files = LinkedHashMap<String, F>()
        private var n = 0
        override fun list() = files.map { (id, f) -> DriveFile(id, f.name, f.updatedAt) }
        override fun download(id: String) = files[id]?.data ?: throw app.cuotiben.sync.HttpError(404, "not found")
        override fun put(existingId: String?, name: String, mime: String, data: ByteArray, updatedAt: Long): String {
            val id = existingId?.takeIf { files.containsKey(it) } ?: "d${++n}"
            files[id] = F(name, data, updatedAt)
            return id
        }
        override fun delete(id: String) { files.remove(id) }
        fun byName(name: String) = files.entries.firstOrNull { it.value.name == name }
        fun json(name: String) = JSONObject(String(byName(name)!!.value.data))
    }

    private fun photo(): Uri {
        val f = File(app.cacheDir, "free_${System.nanoTime()}.jpg")
        Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888).let { b -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        return Uri.fromFile(f)
    }

    private suspend fun say(repo: Repo, id: String, role: String, text: String) {
        repo.dao.insertChat(ChatMsg(questionId = id, role = role, content = text, at = System.currentTimeMillis()))
        repo.touchFree(id)
        Thread.sleep(2)
    }

    /** 模拟重装/新手机：本机随手问全没了（消息、元数据、照片）。 */
    private suspend fun wipeLocal(repo: Repo) {
        for (c in repo.allFreeChats) { repo.dao.deleteChatFor(c.id); c.image?.let { File(it).delete() } }
        repo.prefs.freeChatsJson = "[]"
    }

    @Test fun freeChatRoundTripsThroughDriveAndSavesAsQuestionAfterRestore() = runBlocking {
        val repo = app.repo
        repo.completeSubjectSetup(listOf("高等数学"))
        val drive = FakeDrive()
        val id = repo.createFreeChat("求极限 lim(x→0) sinx/x", photo())
        say(repo, id, "user", "讲讲这道题")
        say(repo, id, "assistant", "用重要极限。\n\n**答案**：1")
        repo.syncWith(drive)
        assertNotNull("元数据+消息传上去", drive.byName("f_$id.json"))
        assertNotNull("照片传上去", drive.byName("fimg_$id.jpg"))
        assertEquals(2, drive.json("f_$id.json").getJSONArray("chat").length())
        assertFalse(repo.allFreeChats.single { it.id == id }.dirty)

        wipeLocal(repo)
        assertNull(repo.freeChat(id))
        repo.syncWith(drive)
        val back = repo.freeChat(id)!!
        assertEquals("求极限 lim(x→0) sinx/x", back.text)
        assertTrue("照片下载回来", File(back.image!!).exists())
        assertEquals(listOf("讲讲这道题", "用重要极限。\n\n**答案**：1"), repo.dao.chatFor(id).map { it.content })
        assertTrue("出现在「最近的对话」", repo.threads().first().any { it.questionId == id })
        assertFalse("拉下来的不算本机修改", repo.allFreeChats.single { it.id == id }.dirty)

        // 恢复后接着聊：再同步，云端有 3 条
        say(repo, id, "user", "为什么能用等价无穷小？")
        repo.syncWith(drive)
        assertEquals(3, drive.json("f_$id.json").getJSONArray("chat").length())

        // 存成错题：题目带照片和整串对话；随手问在云端变成墓碑，照片删掉
        val q = repo.saveFreeAsQuestion(id)
        assertEquals("1", q.correctAnswer)
        assertEquals(QImage.Q, q.imageList.single().group)
        assertEquals(3, repo.dao.chatFor(q.id).size)
        assertNull(repo.freeChat(id))
        repo.syncWith(drive)
        val tomb = drive.json("f_$id.json")
        assertTrue(tomb.getBoolean("deleted"))
        assertEquals(q.id, tomb.getString("movedTo"))
        assertNull("随手问的照片从云端删掉", drive.byName("fimg_$id.jpg"))
        assertEquals("对话随题目同步", 3, drive.json("q_${q.id}.json").getJSONArray("chat").length())

        // 另一台手机还留着这串（旧的、已同步过）：同步后删掉，不留残余
        val stale = FreeChat(id, "求极限 lim(x→0) sinx/x", null, 1, updatedAt = 2, dirty = false, driveFileId = drive.byName("f_$id.json")!!.key)
        repo.prefs.freeChatsJson = FreeChat.encode(listOf(stale))
        repo.dao.insertChat(ChatMsg(questionId = id, role = "user", content = "旧消息", at = 1))
        repo.syncWith(drive)
        assertNull(repo.freeChat(id))
        assertTrue(repo.dao.chatFor(id).isEmpty())
        assertFalse(repo.threads().first().any { it.questionId == id })
        assertEquals(3, repo.dao.chatFor(q.id).size)
    }

    @Test fun deletePropagatesBothWays() = runBlocking {
        val repo = app.repo
        val drive = FakeDrive()
        // 本机删 → 云端墓碑、照片删掉
        val a = repo.createFreeChat("题 A", photo())
        say(repo, a, "user", "问 A")
        repo.syncWith(drive)
        assertNotNull(drive.byName("fimg_$a.jpg"))
        repo.deleteFreeChat(a)
        assertNull(repo.freeChat(a))
        repo.syncWith(drive)
        assertTrue(drive.json("f_$a.json").getBoolean("deleted"))
        assertEquals(0, drive.json("f_$a.json").getJSONArray("chat").length())
        assertNull(drive.byName("fimg_$a.jpg"))
        // 墓碑不会被拉回来变成对话
        repo.syncWith(drive)
        assertNull(repo.freeChat(a))

        // 别的手机删 → 本机同步后删掉
        val b = repo.createFreeChat("题 B", null)
        say(repo, b, "user", "问 B")
        repo.syncWith(drive)
        val e = drive.byName("f_$b.json")!!
        val tomb = FreeChat(b, "", null, 0, updatedAt = e.value.updatedAt + 1000, dirty = false, deleted = true)
        e.value.data = FreeChat.toJson(tomb, emptyList()).toString().toByteArray()
        e.value.updatedAt = tomb.updatedAt
        repo.syncWith(drive)
        assertNull(repo.freeChat(b))
        assertTrue(repo.dao.chatFor(b).isEmpty())
    }

    @Test fun freeChatRoundTripsThroughJsonBackup() = runBlocking {
        val repo = app.repo
        repo.completeSubjectSetup(listOf("线性代数"))
        val id = repo.createFreeChat("求矩阵的秩", photo())
        say(repo, id, "user", "怎么做")
        say(repo, id, "assistant", "化成阶梯形。\n答案：2")
        val bytes = repo.backupJson(includeImages = true)
        assertTrue(JSONObject(String(bytes)).getJSONArray("freeChats").length() == 1)

        wipeLocal(repo)
        repo.importJson(bytes)
        val back = repo.freeChat(id)!!
        assertEquals("求矩阵的秩", back.text)
        assertTrue("照片从备份恢复", File(back.image!!).exists())
        assertTrue("恢复的要同步上去", back.dirty)
        assertEquals(2, repo.dao.chatFor(id).size)
        assertTrue(repo.threads().first().any { it.questionId == id })
        // 再导入一次：不重复
        repo.importJson(bytes)
        assertEquals(2, repo.dao.chatFor(id).size)

        val q = repo.saveFreeAsQuestion(id)
        assertEquals("2", q.correctAnswer)
        assertEquals(1, q.imageList.size)
        assertEquals(2, repo.dao.chatFor(q.id).size)
        assertNull(repo.freeChat(id))
    }

    @Test fun legacyMetadataIsReadAsUnsynced() {
        val old = """[{"id":"free-abc","text":"t","image":null,"at":5}]"""
        val c = FreeChat.decode(old).single()
        assertTrue(c.dirty); assertEquals(5, c.updatedAt); assertFalse(c.deleted)
    }
}
