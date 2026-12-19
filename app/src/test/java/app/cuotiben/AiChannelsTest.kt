package app.cuotiben

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.AiChannel
import app.cuotiben.data.AiChannels
import app.cuotiben.data.Prefs
import app.cuotiben.sync.AiProbe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 0.5.0 讲题助手「渠道」：旧的单一配置迁成一个渠道、新对话默认（沿用上次 / 固定默认）、模型列表解析、测试连接探测能力。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AiChannelsTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()

    @Test fun legacySingleConfigBecomesOneChannel() {
        val sp = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        sp.edit().remove("aiChannels").putString("aiBase", "https://api.deepseek.com/v1").putString("aiModel", "deepseek-chat").putBoolean("aiVision", false).commit()
        val p = Prefs(app)
        val l = p.aiChannels
        assertEquals(1, l.size)
        assertEquals("DeepSeek", l[0].name)
        assertEquals(listOf("deepseek-chat"), l[0].enabled)
        assertEquals("旧设置关了看图", false, l[0].vision)
        assertEquals("deepseek-chat", p.aiModel)
        assertEquals("https://api.deepseek.com/v1", p.aiBaseUrl)
        // 只迁一次：再开一次不会多出一个
        assertEquals(1, Prefs(app).aiChannels.size)
    }

    @Test fun compatSettersAndDefaultModes() {
        val p = app.repo.prefs
        p.aiBaseUrl = "https://ai.invalid/v1"; p.aiModel = "m1"; p.setAiKey("k")
        assertTrue(p.aiConfigured)
        assertEquals(1, p.aiChannels.size)
        val ch = p.aiChannels[0]
        p.upsertChannel(ch.copy(models = listOf("m1", "m2"), enabled = listOf("m1", "m2")))
        // 沿用上次：选了谁就是谁
        p.aiDefaultMode = "last"
        p.selectModel(ch.id, "m2"); assertEquals("m2", p.aiModel)
        // 固定默认：选的是默认；切回沿用上次仍是上次选的
        p.aiDefaultMode = "fixed"
        p.selectModel(ch.id, "m1"); assertEquals("m1", p.aiModel)
        p.aiDefaultMode = "last"; assertEquals("m2", p.aiModel)
        // 取消勾选正在用的模型：自动换成还能用的
        p.upsertChannel(p.channel(ch.id)!!.copy(enabled = listOf("m1")))
        assertEquals("m1", p.aiModel)
        // 第二个渠道；删掉第一个后选中的跟着换
        val id2 = app.repo.newChannel()
        p.upsertChannel(p.channel(id2)!!.copy(name = "Kimi", baseUrl = "https://api.moonshot.cn/v1", models = listOf("kimi"), enabled = listOf("kimi")))
        p.setChannelKey(id2, "k2")
        assertEquals(2, p.aiChannels.size)
        assertEquals(2, p.aiUsableCount)
        p.deleteChannel(ch.id)
        assertEquals("kimi", p.aiModel)
        assertEquals("k2", p.aiKey())
        assertEquals("", p.channelKey(ch.id))
    }

    @Test fun modelListAndProbeParsing() {
        assertEquals(listOf("deepseek-chat", "deepseek-reasoner"), AiProbe.parseModels("""{"object":"list","data":[{"id":"deepseek-reasoner"},{"id":"deepseek-chat"},{"id":"deepseek-chat"}]}"""))
        assertEquals(listOf("a", "b"), AiProbe.parseModels("""{"models":[{"name":"b"},{"name":"a"}]}"""))
        assertEquals(listOf("x"), AiProbe.parseModels("""["x"]"""))
        assertEquals("密钥不对（401）：Invalid API key", AiProbe.friendly(401, """{"error":{"message":"Invalid API key"}}"""))
        assertTrue(AiProbe.looksUnsupported("""{"error":{"message":"This model does not support image input"}}""", listOf("image")))
        assertEquals("DeepSeek", AiChannels.presetName("https://api.deepseek.com/v1/"))
        assertEquals("example", AiChannels.guessName("https://api.example.com/v1"))
        val c = AiChannel("c1", "饭饭API", "https://x/v1", listOf("a"), listOf("a"), vision = null, tools = false)
        val back = AiChannels.decode(AiChannels.encode(listOf(c))).single()
        assertEquals(c, back)
        assertEquals("饭", back.initial)
        assertNull(AiChannels.parseRef("c1|"))
    }

    /** 假的接口：普通对话通、带工具被拒（400 说不支持 tools）、看图通。 */
    @Test fun testConnectionDetectsCapabilities() = runBlocking {
        val repo = app.repo
        val id = repo.newChannel()
        repo.prefs.upsertChannel(repo.prefs.channel(id)!!.copy(name = "测", baseUrl = "https://ai.invalid/v1", models = listOf("m"), enabled = listOf("m")))
        repo.prefs.setChannelKey(id, "k")
        val calls = mutableListOf<String>()
        repo.probe = { _, _ -> FakeProbe(calls) }
        val out = repo.testChannel(id)
        assertEquals(true, out.ok)
        assertEquals(false, out.tools)
        assertEquals(true, out.vision)
        assertEquals(listOf("plain", "tools", "image"), calls)
        assertFalse("关了工具调用的渠道不发工具", run { repo.prefs.selectModel(id, "m"); repo.toolsSupported() })
    }

    private class FakeProbe(val calls: MutableList<String>) : AiProbe("https://ai.invalid/v1", "k") {
        override fun ping(model: String, tools: Boolean, imageB64: String?): Result {
            calls += if (tools) "tools" else if (imageB64 != null) "image" else "plain"
            return if (tools) Result(false, 5, "请求被拒绝（400）：tools not supported", rejected = true) else Result(true, 42)
        }
    }
}
