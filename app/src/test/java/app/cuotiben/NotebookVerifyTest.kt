package app.cuotiben

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.Draft
import app.cuotiben.data.Repo
import app.cuotiben.sync.NbApi
import app.cuotiben.sync.NbSource
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 「在笔记本里问」打开的笔记本里必须真有这道题：
 * 记着「已上传」但笔记本里没有 → 重传；接口没返回来源编号 → 不算上传；上传后等笔记本读完；打开的是这道题所在的那本。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NotebookVerifyTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()

    /** 假笔记本：来源按名字存着状态；[states] 是每次 getSource 依次返回的状态（用完后一直 ACTIVE）。 */
    private class Nb : NbApi {
        val notebooks = LinkedHashMap<String, String>()
        val sources = LinkedHashMap<String, NbSource>() // name → source
        val uploads = mutableListOf<Pair<String, String>>() // notebook to title
        var returnEmpty = false
        var states = ArrayDeque<String>()
        var gets = 0
        override suspend fun listOwned() = notebooks.toMap()
        override suspend fun findByName(displayName: String) = notebooks[displayName]
        override suspend fun sourceCount(notebook: String) = sources.keys.count { it.startsWith("$notebook/") }
        override suspend fun create(displayName: String) = "notebooks/nb-${notebooks.size + 1}".also { notebooks[displayName] = it }
        override suspend fun addFile(notebook: String, title: String, bytes: ByteArray, mime: String): String {
            uploads += notebook to title
            if (returnEmpty) return ""
            val name = "$notebook/sources/s${uploads.size}"
            sources[name] = NbSource(name, title, NbSource.PROCESSING)
            return name
        }
        override suspend fun getSource(name: String): NbSource? {
            gets++
            val s = sources[name] ?: return null
            val st = states.removeFirstOrNull() ?: NbSource.ACTIVE
            return s.copy(state = st, error = if (st == NbSource.FAILED) "The source is empty and contains no content." else "").also { sources[name] = it }
        }
    }

    private fun setup(repo: Repo, nb: Nb) {
        repo.prefs.notebookEnabled = true
        repo.prefs.notebookAuthorized = true
        repo.notebookApi = { nb }
        repo.notebookPdf = { qs, _, _, _ -> qs.joinToString { it.id }.toByteArray() }
        repo.nbPollEveryMs = 5
        repo.nbPollTimeoutMs = 2_000
    }

    @Test fun staleSourceMissingFromNotebookIsReuploaded() = runBlocking {
        val repo = app.repo; val nb = Nb(); setup(repo, nb)
        val q = repo.save(Draft(subject = "高等数学", text = "求极限"))
        val first = repo.askAssistant(repo.dao.get(q.id)!!)
        assertEquals(1, nb.uploads.size)
        assertEquals("https://notebook.google.com/notebook/nb-1", first.url)
        // 来源在笔记本里被删了（或笔记本换过）：记录还在，但笔记本里没有
        nb.sources.clear()
        val again = repo.askAssistant(repo.dao.get(q.id)!!)
        assertEquals("找不到来源要重传", 2, nb.uploads.size)
        assertTrue(again.message, again.message.contains("找不到这道题") && again.message.contains("已放进笔记本"))
        val src = repo.dao.get(q.id)!!.notebookSource!!
        assertTrue(nb.sources.containsKey(src))
        assertFalse(repo.dao.get(q.id)!!.notebookPending)
        // 核实过、没改过：不再上传
        repo.askAssistant(repo.dao.get(q.id)!!)
        assertEquals(2, nb.uploads.size)
    }

    @Test fun sourceRecordedByAnotherDeviceOrLegacyOkIsVerified() = runBlocking {
        val repo = app.repo; val nb = Nb(); setup(repo, nb)
        val a = repo.save(Draft(subject = "线性代数", text = "求特征值"))
        val b = repo.save(Draft(subject = "线性代数", text = "求秩"))
        // 从别的手机/备份同步来的记录（这个账号的笔记本里没有）和旧版的 "ok"
        repo.dao.setNotebookState(a.id, false, "notebooks/elsewhere/sources/zzz")
        repo.dao.setNotebookState(b.id, false, "ok")
        repo.askAssistant(repo.dao.get(a.id)!!)
        assertTrue("别处的来源不可信，要重传", nb.uploads.isNotEmpty())
        assertTrue(NbSource.isSourceName(repo.dao.get(a.id)!!.notebookSource))
        assertTrue(nb.sources.containsKey(repo.dao.get(a.id)!!.notebookSource))
        val n = nb.uploads.size
        repo.askAssistant(repo.dao.get(b.id)!!)
        assertEquals("\"ok\" 核实不了，要重传", n + 1, nb.uploads.size)
        assertTrue(nb.sources.containsKey(repo.dao.get(b.id)!!.notebookSource))
        repo.askAssistant(repo.dao.get(b.id)!!)
        assertEquals("重传过一次后不再重复", n + 1, nb.uploads.size)
    }

    @Test fun emptySourceNameIsNotMarkedUploaded() = runBlocking {
        val repo = app.repo; val nb = Nb(); setup(repo, nb)
        nb.returnEmpty = true
        val q = repo.save(Draft(subject = "高等数学", text = "求导"))
        val r = repo.askAssistant(repo.dao.get(q.id)!!)
        assertEquals(1, nb.uploads.size)
        val cur = repo.dao.get(q.id)!!
        assertTrue("没拿到来源编号：仍在队列", cur.notebookPending)
        assertNull(cur.notebookSource)
        assertTrue(r.message, r.message.contains("没传上去") && r.message.contains("来源编号"))
        assertTrue(repo.prefs.notebookError.isNotEmpty())
        // 接口恢复后再点：传上去
        nb.returnEmpty = false
        val ok = repo.askAssistant(repo.dao.get(q.id)!!)
        assertFalse(repo.dao.get(q.id)!!.notebookPending)
        assertTrue(ok.message, ok.message.contains("已放进笔记本"))
    }

    @Test fun waitsWhileNotebookProcessesTheSource() = runBlocking {
        val repo = app.repo; val nb = Nb(); setup(repo, nb)
        nb.states = ArrayDeque(listOf(NbSource.PROCESSING, NbSource.PROCESSING, NbSource.PROCESSING, NbSource.ACTIVE))
        val q = repo.save(Draft(subject = "大学物理", text = "求加速度"))
        val seen = mutableListOf<String>()
        val r = repo.askAssistant(repo.dao.get(q.id)!!) { seen += it }
        assertTrue(seen.toString(), seen.contains("正在把题放进笔记本…") && seen.contains("笔记本正在读这道题…"))
        assertTrue("轮询到 ACTIVE", nb.gets >= 4)
        assertEquals(NbSource.ACTIVE, nb.sources.values.single().state)
        assertTrue(r.message, r.message.contains("已放进笔记本"))

        // 一直在读：超时也打开，并说明要等一会
        repo.nbPollTimeoutMs = 50
        nb.states = ArrayDeque(List(1000) { NbSource.PROCESSING })
        val q2 = repo.save(Draft(subject = "大学物理", text = "求速度"))
        val r2 = repo.askAssistant(repo.dao.get(q2.id)!!)
        assertTrue(r2.message, r2.message.contains("还在读"))
        assertFalse(repo.dao.get(q2.id)!!.notebookPending)
        assertTrue(r2.url.startsWith("https://notebook.google.com/notebook/nb-"))
    }

    @Test fun failedProcessingIsRequeued() = runBlocking {
        val repo = app.repo; val nb = Nb(); setup(repo, nb)
        nb.states = ArrayDeque(listOf(NbSource.FAILED))
        val q = repo.save(Draft(subject = "高等数学", text = "求积分"))
        val r = repo.askAssistant(repo.dao.get(q.id)!!)
        assertTrue(r.message, r.message.contains("没读成"))
        assertTrue("读失败：重新排队", repo.dao.get(q.id)!!.notebookPending)
        repo.askAssistant(repo.dao.get(q.id)!!)
        assertEquals(2, nb.uploads.size)
        assertFalse(repo.dao.get(q.id)!!.notebookPending)
    }

    @Test fun opensTheNotebookThatHoldsTheSourceAndPromptMatchesPdf() = runBlocking {
        val repo = app.repo; val nb = Nb(); setup(repo, nb)
        val q = repo.save(Draft(subject = "高等数学", text = "求极限 lim x→0 sinx/x"))
        repo.askAssistant(repo.dao.get(q.id)!!)
        val sid = repo.dao.get(q.id)!!.subjectId
        // 科目换了一本新笔记本（满 280 个来源 / 改名重建）：这道题还在第一本里
        repo.prefs.notebookMap = JSONObject(repo.prefs.notebookMap).put(sid, "notebooks/nb-9").toString()
        val r = repo.askAssistant(repo.dao.get(q.id)!!)
        assertEquals("不重传", 1, nb.uploads.size)
        assertEquals("打开题目所在那本", "https://notebook.google.com/notebook/nb-1", r.url)
        val cur = repo.dao.get(q.id)!!
        val title = nb.uploads.single().second
        assertTrue(r.prompt, r.prompt.contains("「$title」"))
        assertTrue(r.prompt, r.prompt.contains("No. ${cur.serial}  高等数学"))
        assertTrue("附整道题", r.prompt.contains("求极限 lim x→0 sinx/x"))
    }
}
