package app.cuotiben

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.Draft
import app.cuotiben.data.QImage
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import app.cuotiben.sync.NbApi
import app.cuotiben.sync.NbSource
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * 「问助手」不重复上传同一道题：
 * 上传途中 Drive 同步改了图片的上传状态 → 不算修改、不再排队；再点一次问助手 → 不再上传，直接打开笔记本。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NotebookAskTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()

    /** 假笔记本：记下每次上传；[during] 在「上传中」时执行（模拟同时进行的 Drive 同步）。 */
    private class FakeNb(var during: suspend () -> Unit = {}) : NbApi {
        val uploads = mutableListOf<String>()
        val notebooks = LinkedHashMap<String, String>()
        override suspend fun listOwned() = notebooks.toMap()
        override suspend fun findByName(displayName: String) = notebooks[displayName]
        override suspend fun sourceCount(notebook: String) = uploads.size
        override suspend fun create(displayName: String) = "notebooks/nb-${notebooks.size + 1}".also { notebooks[displayName] = it }
        override suspend fun addFile(notebook: String, title: String, bytes: ByteArray, mime: String): String {
            during()
            uploads += title
            return "$notebook/sources/s${uploads.size}"
        }
        override suspend fun getSource(name: String): NbSource? {
            val n = name.substringAfterLast("/sources/s").toIntOrNull() ?: return null
            return if (n in 1..uploads.size) NbSource(name, uploads[n - 1], NbSource.ACTIVE) else null
        }
    }

    private fun jpeg(name: String): Uri {
        val f = File(app.cacheDir, name)
        val b = android.graphics.Bitmap.createBitmap(64, 48, android.graphics.Bitmap.Config.ARGB_8888)
        f.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        return Uri.fromFile(f)
    }

    private fun setup(repo: Repo, nb: FakeNb) {
        repo.prefs.notebookEnabled = true
        repo.prefs.notebookAuthorized = true
        repo.notebookApi = { nb }
        repo.notebookPdf = { qs, _, _, _ -> qs.joinToString { it.id }.toByteArray() }
    }

    @Test fun concurrentImageSyncDoesNotRequeueAndSecondAskUploadsNothing() = runBlocking {
        val repo = app.repo
        val nb = FakeNb()
        setup(repo, nb)
        val q = repo.save(Draft(subject = "高等数学", text = "求极限", addImages = listOf(QImage.Q to jpeg("ask.jpg"))))
        assertTrue("新题应排队进笔记本", repo.dao.get(q.id)!!.notebookPending)
        assertFalse(q.imageList.single().uploaded)

        // 上传途中：Drive 同步把图片标成已上传（改的是 images 字段，内容没变）
        nb.during = {
            val cur = repo.dao.get(q.id)!!
            val imgs = cur.imageList.map { it.copy(driveId = "drive-1", uploaded = true) }
            repo.dao.upsert(cur.copy(images = QImage.encode(imgs), imageDriveId = "drive-1", imageUploaded = true, dirty = false))
        }
        val first = repo.askAssistant(repo.dao.get(q.id)!!)
        assertEquals(1, nb.uploads.size)
        assertEquals("https://notebook.google.com/notebook/nb-1", first.url)
        val after = repo.dao.get(q.id)!!
        assertFalse("图片上传状态变了不算修改，不应再排队", after.notebookPending)
        assertEquals("notebooks/nb-1/sources/s1", after.notebookSource)
        assertTrue("同步写的图片状态应保留", after.imageList.single().uploaded)

        // 第二次问助手：不再上传
        nb.during = {}
        val second = repo.askAssistant(after)
        assertEquals("第二次问助手不应再上传", 1, nb.uploads.size)
        assertEquals(first.url, second.url)
        assertTrue(second.message.contains("已在笔记本里"))

        // 只改了错因/复习（不进笔记本内容）的保存：不排队
        repo.save(Draft(id = q.id, subject = "高等数学", text = "求极限", errorCause = "计算失误"))
        assertFalse("内容没变的保存不应排队", repo.dao.get(q.id)!!.notebookPending)
        repo.askAssistant(repo.dao.get(q.id)!!)
        assertEquals(1, nb.uploads.size)

        // 真改了题目：作为修订再传一次（只一次）
        repo.save(Draft(id = q.id, subject = "高等数学", text = "求极限（改）"))
        assertTrue(repo.dao.get(q.id)!!.notebookPending)
        repo.askAssistant(repo.dao.get(q.id)!!)
        assertEquals(2, nb.uploads.size)
        assertTrue(nb.uploads[1].contains("修订"))
        repo.askAssistant(repo.dao.get(q.id)!!)
        assertEquals(2, nb.uploads.size)
    }

    @Test fun doubleTapUploadsOnce() = runBlocking {
        val repo = app.repo
        var release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val nb = FakeNb(during = { release.await() })
        setup(repo, nb)
        val q = repo.save(Draft(subject = "线性代数", text = "求特征值"))
        val a = async(kotlinx.coroutines.Dispatchers.IO) { repo.askAssistant(q) }
        // 等第一次进入上传
        val t0 = System.currentTimeMillis()
        while (nb.notebooks.isEmpty() && System.currentTimeMillis() - t0 < 5000) Thread.sleep(10)
        val b = repo.askAssistant(q)
        assertTrue("第二次点应直接返回「正在上传」", b.busy)
        release.complete(Unit)
        a.await()
        assertEquals(1, nb.uploads.size)
        assertFalse(repo.dao.get(q.id)!!.notebookPending)
    }

    @Test fun contentComparisonIgnoresUploadState() {
        val base = Question(id = "x", serial = 1, subject = "数学", text = "t", createdAt = 0, updatedAt = 0,
            images = QImage.encode(listOf(QImage("k1", QImage.Q, null, false))))
        val synced = base.copy(images = QImage.encode(listOf(QImage("k1", QImage.Q, "d", true))), dirty = false, updatedAt = 5, reps = 3)
        assertFalse(Repo.notebookContentChanged(base, synced))
        assertTrue(Repo.notebookContentChanged(base, base.copy(note = "n")))
        assertTrue(Repo.notebookContentChanged(base, base.copy(images = QImage.encode(listOf(QImage("k2", QImage.Q, null, false))))))
    }
}
