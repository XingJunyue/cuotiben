package app.cuotiben

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.Backends
import app.cuotiben.data.Draft
import app.cuotiben.data.QImage
import app.cuotiben.sync.BaiduPanFolder
import app.cuotiben.sync.CloudError
import app.cuotiben.sync.CloudStore
import app.cuotiben.sync.FolderStore
import app.cuotiben.sync.VersionedStore
import app.cuotiben.sync.WebDavFolder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** 0.5.0 多云同步：按文件名的后端（WebDAV / 百度网盘）、同一套同步逻辑、换后端时一次性搬家。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class CloudSyncTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()

    /** 内存里的一个文件夹（像 WebDAV 那样只认文件名）。 */
    class MemFolder : FolderStore {
        val files = LinkedHashMap<String, ByteArray>()
        override fun names() = files.keys.toList()
        override fun get(name: String) = files[name] ?: throw CloudError("网盘里找不到这个文件")
        override fun putFile(name: String, data: ByteArray, mime: String) { files[name] = data }
        override fun remove(name: String) { files.remove(name) }
    }

    @Test fun versionedNamesCarryUpdatedAt() {
        assertEquals("q_a@123.json", VersionedStore.encode("q_a.json", 123))
        assertEquals("img_k.jpg", VersionedStore.encode("img_k.jpg", 123))
        assertEquals("q_a.json" to 123L, VersionedStore.decode("q_a@123.json"))
        assertEquals("f_free-x.json" to 9L, VersionedStore.decode("f_free-x@9.json"))
        assertEquals("img_k.jpg" to 0L, VersionedStore.decode("img_k.jpg"))
        assertEquals("旧版没带时间的按 0", "q_b.json" to 0L, VersionedStore.decode("q_b.json"))

        val mem = MemFolder(); val s = VersionedStore(mem)
        val id1 = s.put(null, "q_a.json", "application/json", "1".toByteArray(), 100)
        val id2 = s.put(id1, "q_a.json", "application/json", "2".toByteArray(), 200)
        assertEquals(listOf("q_a@200.json"), mem.names())
        // 另一台手机写了更新的版本、还没删旧的：只认最新的，下次写时旧的一起清掉
        mem.putFile("q_a@300.json", "3".toByteArray(), "application/json")
        val l = s.list()
        assertEquals(1, l.size); assertEquals(300L, l[0].updatedAt); assertEquals("3", String(s.download(l[0].id)))
        s.put(l[0].id, "q_a.json", "application/json", "4".toByteArray(), 400)
        assertEquals(listOf("q_a@400.json"), mem.names())
        assertTrue(id2 != l[0].id)
    }

    @Test fun webDavPropfindParsing() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response><d:href>/dav/%E9%94%99%E9%A2%98%E6%9C%AC/</d:href></d:response>
              <d:response><d:href>/dav/%E9%94%99%E9%A2%98%E6%9C%AC/q_abc%40171.json</d:href></d:response>
              <d:response><D:href xmlns:D="DAV:">https://dav.jianguoyun.com/dav/%E9%94%99%E9%A2%98%E6%9C%AC/img_k1.jpg</D:href></d:response>
              <d:response><href>/dav/%E9%94%99%E9%A2%98%E6%9C%AC/sub/</href></d:response>
            </d:multistatus>"""
        assertEquals(listOf("q_abc@171.json", "img_k1.jpg"), WebDavFolder.parseNames(xml))
        assertEquals("https://dav.jianguoyun.com/dav/", WebDavFolder.normalize("https://dav.jianguoyun.com/dav")?.toString())
        assertNull(WebDavFolder.normalize("不是网址"))
    }

    @Test fun baiduImplicitCallbackAndBlocks() {
        val r = BaiduPanFolder.parseCallback("https://openapi.baidu.com/oauth/2.0/login_success#expires_in=2592000&access_token=121.abc.def-xyz&session_secret=&scope=basic+netdisk")
        assertEquals("121.abc.def-xyz" to 2592000L, r)
        assertNull(BaiduPanFolder.parseCallback("https://openapi.baidu.com/oauth/2.0/authorize?x=1"))
        assertNull("拒绝授权时没有令牌", BaiduPanFolder.parseCallback("https://openapi.baidu.com/oauth/2.0/login_success#error=access_denied"))
        assertEquals(listOf("900150983cd24fb0d6963f7d28e17f72"), BaiduPanFolder.blockList("abc".toByteArray()))
        assertEquals(3, BaiduPanFolder.blockList(ByteArray(BaiduPanFolder.BLOCK * 2 + 1)).size)
        assertTrue(BaiduPanFolder.authorizeUrl("KEY").contains("response_type=token") && BaiduPanFolder.authorizeUrl("KEY").contains("redirect_uri=oob"))
    }

    private fun photo(): Uri {
        val f = File(app.cacheDir, "cs_${System.nanoTime()}.jpg")
        Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888).let { b -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        return Uri.fromFile(f)
    }

    @Test fun sameSyncLogicRunsOnWebDavStyleFolder() = runBlocking {
        val repo = app.repo
        repo.completeSubjectSetup(listOf("高等数学"))
        val q = repo.save(Draft(subject = "高等数学", text = "求极限", addImages = listOf(QImage.Q to photo())))
        val mem = MemFolder()
        repo.syncWith(VersionedStore(mem))
        val names = mem.names()
        assertTrue("题目记录按「q_id@时间.json」存", names.any { it.startsWith("q_${q.id}@") && it.endsWith(".json") })
        val local = repo.dao.get(q.id)!!
        assertFalse(local.dirty)
        val img = local.imageList.single()
        assertTrue(img.uploaded); assertEquals("img_${img.key}.jpg", img.driveId)
        assertTrue(names.contains("img_${img.key}.jpg"))

        // 改一下再同步：旧版本被替换，不留两份
        repo.save(Draft(id = q.id, subject = "高等数学", text = "求极限（改）"))
        repo.syncWith(VersionedStore(mem))
        assertEquals(1, mem.names().count { it.startsWith("q_${q.id}@") })

        // 删除：墓碑传上去，图片删掉
        repo.delete(q.id)
        repo.syncWith(VersionedStore(mem))
        assertFalse(mem.names().contains("img_${img.key}.jpg"))
        assertTrue(String(mem.get(mem.names().first { it.startsWith("q_${q.id}@") })).contains("\"deleted\":true"))
    }

    @Test fun switchingBackendMigratesOnceAndRelinksIds() = runBlocking {
        val repo = app.repo
        repo.completeSubjectSetup(listOf("线性代数"))
        val drive = FreeChatSyncTest.FakeDrive()
        val mem = MemFolder()
        val dav = VersionedStore(mem)
        repo.cloudOverride = { id -> if (id == Backends.GDRIVE) drive else if (id == Backends.WEBDAV) dav else null }
        // 先用 Drive 同步过
        repo.prefs.signedIn = true
        val q = repo.save(Draft(subject = "线性代数", text = "求特征值", addImages = listOf(QImage.Q to photo())))
        assertFalse(repo.syncNow())
        assertTrue(repo.prefs.lastSync > 0)
        val driveImgId = repo.dao.get(q.id)!!.imageList.single().driveId!!
        assertFalse("Drive 的 id 不是文件名", driveImgId.startsWith("img_"))
        // 本机原图上传后就删了（只剩缩略图）：只能从旧后端搬
        repo.images.deletePending(repo.dao.get(q.id)!!.imageList.single().key)

        // 换到 WebDAV，并搬家
        repo.prefs.davUrl = "https://dav.example.com/dav/"; repo.prefs.davUser = "u"; repo.prefs.setDavPass("p"); repo.prefs.davOk = true
        assertTrue(repo.prefs.backendReady(Backends.WEBDAV))
        repo.switchBackend(Backends.WEBDAV, migrate = true)
        assertEquals(Backends.WEBDAV, repo.prefs.syncBackend)
        assertEquals(Backends.GDRIVE, repo.prefs.migrateFrom)
        assertFalse(repo.syncNow())
        assertEquals("", repo.prefs.syncError)
        assertEquals("", repo.prefs.migrateFrom)
        assertFalse(repo.prefs.relinkPending)
        val key = repo.dao.get(q.id)!!.imageList.single().key
        assertNotNull("图片搬过来了", mem.files["img_$key.jpg"])
        assertTrue(mem.names().any { it.startsWith("q_${q.id}@") })
        val after = repo.dao.get(q.id)!!
        assertEquals("本机记的图片 id 换成新后端的", "img_$key.jpg", after.imageList.single().driveId)
        assertTrue(after.driveFileId!!.startsWith("q_${q.id}@"))
        // 新后端里的记录带的还是 Drive 的图片 id 也没关系：下载时按新后端的列表改正
        repo.cloudOverride = null
        repo.prefs.signedIn = false; repo.prefs.davOk = false
        repo.prefs.syncBackend = Backends.GDRIVE
    }
}
