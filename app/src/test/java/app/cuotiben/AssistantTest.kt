package app.cuotiben

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.ChatMsg
import app.cuotiben.data.Draft
import app.cuotiben.data.QImage
import app.cuotiben.data.Repo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.cuotiben.data.Question
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** 「助手」栏：随手问不建题目、不改表结构；「存成错题」建题并把整串对话挪过去；题目对话也进「最近的对话」。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AssistantTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()

    @Test fun freeChatSavesAsQuestionAndMovesHistory() = runBlocking {
        val repo = app.repo
        repo.completeSubjectSetup(listOf("高等数学", "线性代数"))
        val img = File(app.cacheDir, "ask.jpg").also { f ->
            Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).let { b -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        }
        val before = repo.dao.all().size
        val id = repo.createFreeChat("求极限 lim(x→0) (1−cos x)/x²", Uri.fromFile(img))
        assertTrue(id.startsWith("free-"))
        assertEquals("随手问不建题目", before, repo.dao.all().size)
        val meta = repo.freeChat(id)!!
        assertTrue("照片复制进私有目录", File(meta.image!!).exists())
        val t = System.currentTimeMillis()
        repo.dao.insertChat(ChatMsg(questionId = id, role = "user", content = "讲讲这道题", at = t, kind = Repo.CHAT_EXPLAIN))
        repo.dao.insertChat(ChatMsg(questionId = id, role = "assistant", content = "用等价无穷小 1−cos x ~ x²/2。\n\n**答案**：1/2", at = t + 1))
        // 一道普通题目也聊过：两串都在「最近的对话」里
        val q0 = repo.save(Draft(subject = "高等数学", text = "已有的题"))
        repo.dao.insertChat(ChatMsg(questionId = q0.id, role = "user", content = "我错在哪", at = t + 2, kind = Repo.CHAT_MISTAKE))
        val threads = repo.threads().first()
        assertEquals(listOf(q0.id, id), threads.map { it.questionId })

        val keep = repo.prefs.lastSubjectId
        val q = repo.saveFreeAsQuestion(id)
        assertEquals("求极限 lim(x→0) (1−cos x)/x²", q.text)
        assertEquals("1/2", q.correctAnswer)
        assertTrue(q.note.contains("等价无穷小"))
        assertEquals(QImage.Q, q.imageList.single().group)
        assertEquals("对话挪进题目", 2, repo.dao.chatFor(q.id).size)
        assertTrue(repo.dao.chatFor(id).isEmpty())
        assertNull(repo.freeChat(id))
        assertTrue("临时照片删掉", !File(meta.image!!).exists())
        assertEquals("不改下次录题的默认科目", keep, repo.prefs.lastSubjectId)
        assertTrue(repo.threads().first().any { it.questionId == q.id })
    }

    @Test fun typedQuestionPromptAndDelete() = runBlocking {
        val repo = app.repo
        val id = repo.createFreeChat("", null)
        val fq = Question(id = id, serial = 0, subject = "", createdAt = 0, updatedAt = 0)
        val msgs = Repo.chatMessages(fq, listOf(ChatMsg(questionId = id, role = "user", content = "∫x eˣ dx 怎么算", at = 1)), emptyList(), free = true)
        val sys = msgs.getJSONObject(0).getString("content")
        assertTrue(sys, sys.contains("见学生的第一条消息") && sys.contains("未定"))
        repo.dao.insertChat(ChatMsg(questionId = id, role = "user", content = "hi", at = 1))
        repo.deleteFreeChat(id)
        assertNull(repo.freeChat(id)); assertTrue(repo.dao.chatFor(id).isEmpty())
    }
}
