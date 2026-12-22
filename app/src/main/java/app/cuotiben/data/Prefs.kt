package app.cuotiben.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject

/** 设置：普通项在 SharedPreferences，API Key 在 EncryptedSharedPreferences。均为 Compose 可观察状态。 */
class Prefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure: SharedPreferences = openSecure(ctx)

    companion object {
        // 默认不预填任何账号：别人下载安装后登录时自己选 Google 账号
        const val DEFAULT_ACCOUNT = ""
        /** OAuth 所在 GCP 项目（项目号 536250600386），作为 x-goog-user-project 默认值 */
        const val DEFAULT_GCP_PROJECT = "cuotiben-518008"
        const val DEFAULT_NB_URL = "https://notebook.google.com/notebook/{id}"
        private const val OLD_NB_URL = "https://notebooklm.google.com/notebook/{id}"
        private const val OLD_DEFAULT_ACCOUNT = "orlando422537976@gmail.com"
        private const val OLD_DEFAULT_ACCOUNT_2 = "422537976xingjunyue@gmail.com"

        private fun tryOpen(ctx: Context): SharedPreferences {
            val key = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            return EncryptedSharedPreferences.create(
                ctx, "secure", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }

        /** 加密存储打不开（密钥库异常/文件损坏）时删掉旧文件重建一次；仍失败则退回普通存储。 */
        private fun openSecure(ctx: Context): SharedPreferences = runCatching { tryOpen(ctx) }.recoverCatching {
            android.util.Log.w("Prefs", "EncryptedSharedPreferences failed, resetting", it)
            runCatching { ctx.deleteSharedPreferences("secure") }
            runCatching { java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS) }
            tryOpen(ctx)
        }.getOrElse {
            android.util.Log.w("Prefs", "falling back to plain prefs for secrets", it)
            ctx.getSharedPreferences("secure_plain", Context.MODE_PRIVATE)
        }
    }

    /** 0.5.4：跨设备同步的一项设置（值统一转成字符串）。 */
    private interface Item { val key: String; val default: String; fun get(): String; fun put(x: String) }
    /** 可同步的固定设置（构造时登记，见 [sync] 参数）。 */
    private val syncedItems = LinkedHashMap<String, Item>()

    private inner class S(override val key: String, d: String, sync: Boolean = false) : Item {
        var v by mutableStateOf(sp.getString(key, d) ?: d)
        override val default = d
        init { if (sync) syncedItems[key] = this }
        fun set(x: String) { setRaw(x); if (key in syncedItems) settingsChanged() }
        fun setRaw(x: String) { v = x; sp.edit().putString(key, x).apply() }
        override fun get() = v
        override fun put(x: String) = setRaw(x)
    }
    private inner class B(override val key: String, d: Boolean, sync: Boolean = false) : Item {
        var v by mutableStateOf(sp.getBoolean(key, d))
        override val default = d.toString()
        init { if (sync) syncedItems[key] = this }
        fun set(x: Boolean) { setRaw(x); if (key in syncedItems) settingsChanged() }
        fun setRaw(x: Boolean) { v = x; sp.edit().putBoolean(key, x).apply() }
        override fun get() = v.toString()
        override fun put(x: String) = setRaw(x == "true")
    }
    private inner class L(override val key: String, d: Long, sync: Boolean = false) : Item {
        var v by mutableStateOf(sp.getLong(key, d))
        override val default = d.toString()
        init { if (sync) syncedItems[key] = this }
        fun set(x: Long) { setRaw(x); if (key in syncedItems) settingsChanged() }
        fun setRaw(x: Long) { v = x; sp.edit().putLong(key, x).apply() }
        override fun get() = v.toString()
        override fun put(x: String) { x.toLongOrNull()?.let { setRaw(it) } }
    }

    private val _account = S("account", DEFAULT_ACCOUNT)
    var account: String get() = _account.v; set(x) = _account.set(x)
    private val _signedIn = B("signedIn", false)
    var signedIn: Boolean get() = _signedIn.v; set(x) = _signedIn.set(x)
    private val _lastSync = L("lastSync", 0L)
    var lastSync: Long get() = _lastSync.v; set(x) = _lastSync.set(x)
    private val _syncError = S("syncError", "")
    var syncError: String get() = _syncError.v; set(x) = _syncError.set(x)
    private val _syncing = B("syncing", false)
    var syncing: Boolean get() = _syncing.v; set(x) = _syncing.set(x)

    private val _nbEnabled = B("nbEnabled", false, sync = true)
    var notebookEnabled: Boolean get() = _nbEnabled.v; set(x) = _nbEnabled.set(x)
    private val _nbAuthorized = B("nbAuthorized", false)
    var notebookAuthorized: Boolean get() = _nbAuthorized.v; set(x) = _nbAuthorized.set(x)
    private val _gcp = S("gcpProject", DEFAULT_GCP_PROJECT, sync = true)
    var gcpProject: String get() = _gcp.v; set(x) = _gcp.set(x.trim())
    private val _nbUrl = S("nbUrl", DEFAULT_NB_URL, sync = true)
    var notebookUrlTemplate: String get() = _nbUrl.v; set(x) = _nbUrl.set(x.trim())
    // —— 科目（用户自管；id 不变，名字可改）——
    private val _subjects = S("subjects", "") // JSON [{id,name}]；空串 = 还没初始化
    var subjectsJson: String get() = _subjects.v; set(x) = setLists(subjects = x)
    val subjects: List<Subject> get() = Subjects.decode(subjectsJson)
    private val _subjectsSetup = B("subjectsSetup", false) // 全新安装的一次性课程勾选已完成
    var subjectsSetupDone: Boolean get() = _subjectsSetup.v; set(x) = _subjectsSetup.set(x)
    private val _lastSubject = S("lastSubject", "")
    var lastSubjectId: String get() = _lastSubject.v; set(x) = _lastSubject.set(x)
    private val _nbById = B("nbById", false) // 笔记本映射已从「学科名」迁到「科目 id」
    var notebookKeyedById: Boolean get() = _nbById.v; set(x) = _nbById.set(x)

    private val _nbMap = S("nbMap", "{}") // 科目 id → 当前（最新）笔记本 name
    var notebookMap: String get() = _nbMap.v; set(x) { _nbMap.set(x); settingsChanged() }
    private val _nbMeta = S("nbMeta", "{}") // 科目 id → {idx, count}：第几本、已有来源数
    var notebookMeta: String get() = _nbMeta.v; set(x) { _nbMeta.set(x); settingsChanged() }
    private val _nbError = S("nbError", "")
    var notebookError: String get() = _nbError.v; set(x) = _nbError.set(x)
    private val _freeChats = S("freeChats", "[]") // 「助手」栏随手问的元数据（见 FreeChat）
    var freeChatsJson: String get() = _freeChats.v; set(x) = _freeChats.set(x)
    private val _lastAsk = S("lastAsk", "")
    var lastAskId: String get() = _lastAsk.v; set(x) = _lastAsk.set(x)

    private val _remind = B("remind", true, sync = true)
    var reminderEnabled: Boolean get() = _remind.v; set(x) = _remind.set(x)
    private val _remindMin = L("remindMin", 20L * 60, sync = true)
    var reminderMinuteOfDay: Long get() = _remindMin.v; set(x) = _remindMin.set(x)
    private val _darkFollow = B("darkFollow", false, sync = true)
    var darkFollowSystem: Boolean get() = _darkFollow.v; set(x) = _darkFollow.set(x)

    /** 不支持工具调用（function calling）的「接口地址|模型」：助手对它们只聊天，不操作 App。 */
    private val _aiNoTools = S("aiNoTools", "[]", sync = true)
    var aiNoToolsJson: String get() = _aiNoTools.v; set(x) = _aiNoTools.set(x)
    // —— 0.5.0：讲题助手改成「渠道」列表（见 [AiChannel]）；下面的 aiBaseUrl / aiModel / aiKey 都指向当前选中的模型 ——
    private val _aiBase = S("aiBase", "") // 0.4.0 及以前的单一配置，只用来迁移
    private val _aiModel = S("aiModel", "")
    private val _aiVision = B("aiVision", true)
    private val _aiAutoSubject = B("aiAutoSubject", true, sync = true)
    var aiAutoSubject: Boolean get() = _aiAutoSubject.v; set(x) = _aiAutoSubject.set(x)
    private val _aiAutoTag = B("aiAutoTag", true, sync = true)
    var aiAutoTag: Boolean get() = _aiAutoTag.v; set(x) = _aiAutoTag.set(x)
    /** 0.5.1：保存后让 AI 读图，把题干/我的错解/标准答案转成文字补进空栏（只在能看图的渠道上）。 */
    private val _aiAutoRead = B("aiAutoRead", true, sync = true)
    var aiAutoRead: Boolean get() = _aiAutoRead.v; set(x) = _aiAutoRead.set(x)
    /** 0.5.3：没有标准答案时，保存后让 AI 顺便给一份参考答案（默认开）。 */
    private val _aiAutoAnswer = B("aiAutoAnswer", true, sync = true)
    var aiAutoAnswer: Boolean get() = _aiAutoAnswer.v; set(x) = _aiAutoAnswer.set(x)

    private val _aiChannels = S("aiChannels", "")
    val aiChannels: List<AiChannel> get() = AiChannels.decode(_aiChannels.v)
    private fun saveChannels(l: List<AiChannel>) { _aiChannels.set(AiChannels.encode(l)); settingsChanged() }
    /** 新对话默认：last = 沿用上次选的模型；fixed = 固定用一个默认模型。 */
    private val _aiMode = S("aiDefaultMode", "last", sync = true)
    var aiDefaultMode: String get() = _aiMode.v; set(x) = _aiMode.set(x)
    private val _aiLast = S("aiLastModel", "", sync = true)
    private val _aiFixed = S("aiFixedModel", "", sync = true)
    /** 当前用的「渠道 id|模型」（按新对话默认的方式取）。 */
    val aiSelectedRef: String get() = if (aiDefaultMode == "fixed") _aiFixed.v.ifEmpty { _aiLast.v } else _aiLast.v

    fun channel(id: String): AiChannel? = aiChannels.firstOrNull { it.id == id }
    fun upsertChannel(c: AiChannel) {
        val l = aiChannels
        saveChannels(if (l.any { it.id == c.id }) l.map { if (it.id == c.id) c else it } else l + c)
        if (AiChannels.parseRef(aiSelectedRef)?.let { (id, m) -> channel(id)?.usableModels?.contains(m) } != true) fixSelection()
    }
    fun deleteChannel(id: String) {
        saveChannels(aiChannels.filter { it.id != id })
        runCatching { secure.edit().remove("aiKey:$id").apply() }
        _aiKeyVersion++
        fixSelection()
    }
    /** 选中的模型没了（渠道删了 / 模型取消勾选）：换成第一个能用的。 */
    private fun fixSelection() {
        val first = aiChannels.firstOrNull { it.usableModels.isNotEmpty() && channelKey(it.id).isNotEmpty() } ?: aiChannels.firstOrNull { it.usableModels.isNotEmpty() }
        val ref = first?.let { AiChannels.ref(it.id, it.usableModels.first()) } ?: ""
        for (f in listOf(_aiLast, _aiFixed)) {
            val ok = AiChannels.parseRef(f.v)?.let { (id, m) -> channel(id)?.usableModels?.contains(m) } == true
            if (!ok) f.set(ref)
        }
    }
    /** 选一个模型：沿用上次时记成「上次」，固定默认时记成默认。 */
    fun selectModel(channelId: String, model: String) {
        val r = AiChannels.ref(channelId, model)
        if (aiDefaultMode == "fixed") _aiFixed.set(r) else _aiLast.set(r)
    }
    val currentChannel: AiChannel? get() = AiChannels.parseRef(aiSelectedRef)?.let { channel(it.first) }

    private var _aiKeyVersion by mutableStateOf(0)
    fun channelKey(id: String): String { _aiKeyVersion; return runCatching { secure.getString("aiKey:$id", "") }.getOrNull() ?: "" }
    fun setChannelKey(id: String, k: String) { runCatching { secure.edit().putString("aiKey:$id", k.trim()).apply() }; _aiKeyVersion++ }

    /** 渠道数 / 可用模型数（设置页顶上那行）。 */
    val aiUsableCount: Int get() = aiChannels.filter { channelKey(it.id).isNotEmpty() && it.baseUrl.startsWith("http") }.sumOf { it.usableModels.size }

    var aiBaseUrl: String
        get() = currentChannel?.baseUrl ?: ""
        set(x) { val c = ensureCurrent(); upsertChannel(c.copy(baseUrl = x.trim().trimEnd('/'), name = c.name.ifBlank { AiChannels.guessName(x) })) }
    var aiModel: String
        get() = AiChannels.parseRef(aiSelectedRef)?.second ?: ""
        set(x) {
            val m = x.trim(); val c = ensureCurrent()
            upsertChannel(c.copy(models = (c.models + m).distinct(), enabled = (c.enabled + m).distinct()))
            selectModel(c.id, m)
        }
    /** 识图：当前渠道测出来 / 手动设的；没测过按「能」。 */
    var aiVision: Boolean
        get() = currentChannel?.vision ?: _aiVision.v
        set(x) { currentChannel?.let { upsertChannel(it.copy(vision = x)) } ?: _aiVision.set(x) }
    val aiKeySet: Boolean get() = aiKey().isNotEmpty()
    fun aiKey(): String = currentChannel?.let { channelKey(it.id) } ?: ""
    fun setAiKey(k: String) { setChannelKey(ensureCurrent().id, k) }
    val secureAvailable get() = true
    val aiConfigured: Boolean get() = aiBaseUrl.startsWith("http") && aiModel.isNotEmpty() && aiKeySet

    /** 旧代码 / 测试按单一配置写：没有当前渠道就建一个。 */
    private fun ensureCurrent(): AiChannel {
        currentChannel?.let { return it }
        val c = aiChannels.firstOrNull() ?: AiChannel(id = "ch-" + java.util.UUID.randomUUID().toString().take(8), name = "", baseUrl = "").also { saveChannels(aiChannels + it) }
        if (_aiLast.v.isEmpty()) _aiLast.set(AiChannels.ref(c.id, c.usableModels.firstOrNull() ?: ""))
        return c
    }

    /** 0.4.0 的单一配置（地址 + 密钥 + 模型）迁成一个渠道，只做一次。 */
    private fun migrateAi() {
        if (_aiChannels.v.isNotEmpty()) return
        val base = _aiBase.v; val model = _aiModel.v
        val key = runCatching { secure.getString("aiKey", null) }.getOrNull().orEmpty()
        if (base.isBlank() && model.isBlank() && key.isBlank()) { _aiChannels.set("[]"); return }
        val id = "ch-legacy"
        val c = AiChannel(id, AiChannels.guessName(base), base, listOfNotNull(model.takeIf { it.isNotBlank() }), listOfNotNull(model.takeIf { it.isNotBlank() }), vision = if (_aiVision.v) null else false)
        saveChannels(listOf(c))
        if (key.isNotBlank()) setChannelKey(id, key)
        if (model.isNotBlank()) _aiLast.set(AiChannels.ref(id, model))
    }

    // —— 0.5.0：同步后端（见 [Backends]）——
    private val _backend = S("syncBackend", "")
    /** 当前同步后端；0.4.0 及以前没有这一项 = Google Drive。 */
    var syncBackend: String get() = _backend.v.ifEmpty { Backends.GDRIVE }; set(x) = _backend.set(x)
    private val _migrateFrom = S("migrateFrom", "")
    /** 换后端后等着搬数据的旧后端（空 = 不用搬）。 */
    var migrateFrom: String get() = _migrateFrom.v; set(x) = _migrateFrom.set(x)
    private val _relink = B("relinkPending", false)
    /** 换了后端、本机记的云端文件 id 还没对上新后端。 */
    var relinkPending: Boolean get() = _relink.v; set(x) = _relink.set(x)
    private val _davUrl = S("davUrl", app.cuotiben.sync.WebDavFolder.JIANGUOYUN)
    var davUrl: String get() = _davUrl.v; set(x) = _davUrl.set(x.trim())
    private val _davUser = S("davUser", "")
    var davUser: String get() = _davUser.v; set(x) = _davUser.set(x.trim())
    private val _davFolder = S("davFolder", app.cuotiben.sync.WebDavFolder.DEFAULT_FOLDER)
    var davFolder: String get() = _davFolder.v; set(x) = _davFolder.set(x.trim().trim('/'))
    private val _davOk = B("davOk", false)
    /** 测试连接通过过（改了地址 / 账号 / 密码就要重新测）。 */
    var davOk: Boolean get() = _davOk.v; set(x) = _davOk.set(x)
    fun davPass(): String { _aiKeyVersion; return runCatching { secure.getString("davPass", "") }.getOrNull() ?: "" }
    fun setDavPass(p: String) { runCatching { secure.edit().putString("davPass", p).apply() }; _aiKeyVersion++ }
    private val _baiduExp = L("baiduExpires", 0L)
    var baiduExpires: Long get() = _baiduExp.v; set(x) = _baiduExp.set(x)
    fun baiduToken(): String { _aiKeyVersion; return runCatching { secure.getString("baiduToken", "") }.getOrNull() ?: "" }
    fun setBaiduToken(t: String) { runCatching { secure.edit().putString("baiduToken", t).apply() }; _aiKeyVersion++ }

    fun backendReady(id: String): Boolean = when (id) {
        Backends.GDRIVE -> signedIn
        Backends.WEBDAV -> davOk && davUser.isNotBlank() && davPass().isNotEmpty() && davUrl.startsWith("http")
        Backends.BAIDU -> Backends.baiduAvailable && baiduToken().isNotEmpty() && baiduExpires > System.currentTimeMillis()
        else -> false
    }
    /** 当前后端配好了，可以同步。 */
    val syncReady: Boolean get() = backendReady(syncBackend)
    /** 当前后端给用户看的账号（没有就空）。 */
    val syncAccount: String get() = when (syncBackend) {
        Backends.GDRIVE -> account
        Backends.WEBDAV -> davUser
        else -> ""
    }

    // —— 考前模式 ——
    private val _examOn = B("examOn", false)
    var examEnabled: Boolean get() = _examOn.v; set(x) = _examOn.set(x)
    private val _examDate = L("examDate", 0L) // 考试当天 00:00 的本地时间戳
    var examDate: Long get() = _examDate.v; set(x) = _examDate.set(x)
    private val _examStart = L("examStart", 0L)
    var examStart: Long get() = _examStart.v; set(x) = _examStart.set(x)
    private val _examSubjects = S("examSubjects", "")
    var examSubjects: List<String> get() = splitList(_examSubjects.v); set(x) = _examSubjects.set(joinList(x))
    private val _examName = S("examName", "")
    var examName: String get() = _examName.v; set(x) = _examName.set(x)

    // —— 0.2.0：多场考试（JSON 列表，见 [Exam]）——
    private val _exams = S("exams", "")
    var examsJson: String get() = _exams.v; set(x) = setLists(exams = x)
    val exams: List<Exam> get() = Exam.decode(examsJson)
    private val _examsMigrated = B("examsMigrated", false)

    // —— 0.2.0：连续答对几次自动归档（0 = 不自动归档）——
    private val _archiveAfter = L("archiveAfter", 3L, sync = true)
    var archiveAfter: Int get() = _archiveAfter.v.toInt(); set(x) = _archiveAfter.set(x.coerceIn(0, 20).toLong())

    // —— 0.5.4：科目、考试跨设备同步（见 [MetaSync]）——
    /** 打时间戳用的时钟（测试里换掉）。 */
    var clock: () -> Long = { System.currentTimeMillis() }
    private val _meta = S("metaDoc", "") // 科目、考试的同步记录（含墓碑）
    private val _metaDirty = B("metaDirty", false)
    /** 本机改过科目/考试，还没传上云端。 */
    var metaDirty: Boolean get() = _metaDirty.v; set(x) = _metaDirty.set(x)
    /** 每改一次加一（同步时用来判断上传途中有没有又改）。 */
    @Volatile var metaRev = 0L
        private set
    private val metaLock = Any()

    /** 本机科目/考试的全部同步记录；0.5.4 以前就有、还没记过的按 updatedAt = 0 补上。 */
    fun metaDoc(): MetaDoc = synchronized(metaLock) { MetaSync.withLegacy(MetaSync.decode(_meta.v), subjects, exams) }

    /** 本地改科目/考试列表：比对前后打时间戳、标脏。 */
    private fun setLists(subjects: String? = null, exams: String? = null) = synchronized(metaLock) {
        val before = metaDoc()
        var doc = before
        val now = clock()
        if (subjects != null) { doc = MetaSync.stampSubjects(doc, Subjects.decode(subjects), now); _subjects.set(subjects) }
        if (exams != null) { doc = MetaSync.stampExams(doc, Exam.decode(exams), now); _exams.set(exams) }
        if (doc != before || _meta.v.isEmpty()) _meta.set(MetaSync.encode(doc))
        if (doc != before) { metaRev++; if (!metaDirty) metaDirty = true }
    }

    /** 合并结果（来自云端或备份）直接落地，不再打时间戳。 */
    fun applyMetaDoc(doc: MetaDoc) = synchronized(metaLock) {
        val subs = MetaSync.liveSubjects(doc)
        if (subs.isNotEmpty() || _subjects.v.isNotEmpty()) _subjects.set(Subjects.encode(subs))
        _exams.set(Exam.encode(MetaSync.liveExams(doc)))
        applySettings(doc)
        _meta.set(MetaSync.encode(doc))
        metaRev++
    }

    // —— 0.5.4：设置同步（渠道的密钥、同步后端的登录、本机状态都不在里面）——

    /** 渠道里跨设备同步的部分：不含密钥，也不含本机测试结果（ok / 延迟 / 出错信息）。 */
    private fun channelSyncValue(c: AiChannel, pos: Int): String = JSONObject().put("id", c.id).put("name", c.name).put("baseUrl", c.baseUrl)
        .put("models", JSONArray(c.models)).put("enabled", JSONArray(c.enabled))
        .put("vision", c.vision ?: JSONObject.NULL).put("tools", c.tools ?: JSONObject.NULL).put("kind", c.kind).put("pos", pos).toString()

    /** 这台设备现在的全部可同步设置：固定项 + `ch:<渠道 id>` + `nb:<科目 id>`（笔记本 name 与轮换序号/来源数）。 */
    fun syncedSettings(): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        for ((k, it) in syncedItems) m[k] = it.get()
        AiChannels.decode(_aiChannels.v).forEachIndexed { i, c -> m["ch:" + c.id] = channelSyncValue(c, i) }
        val map = runCatching { JSONObject(_nbMap.v) }.getOrDefault(JSONObject()); val meta = runCatching { JSONObject(_nbMeta.v) }.getOrDefault(JSONObject())
        for (sid in (map.keys().asSequence() + meta.keys().asSequence()).toSortedSet()) {
            m["nb:$sid"] = JSONObject().put("nb", map.opt(sid) ?: JSONObject.NULL).put("meta", meta.opt(sid) ?: JSONObject.NULL).toString()
        }
        return m
    }
    private fun settingDefaults(): Map<String, String> = syncedItems.mapValues { it.value.default }

    /** 改了一项可同步设置：打时间戳、标脏。 */
    private fun settingsChanged() = synchronized(metaLock) {
        val before = MetaSync.decode(_meta.v)
        val doc = MetaSync.stampSettings(before, syncedSettings(), settingDefaults(), clock())
        if (doc != before) { _meta.set(MetaSync.encode(doc)); metaRev++; if (!metaDirty) metaDirty = true }
    }

    private val _chFromSync = S("chFromSync", "[]") // 本机：从别的设备同步来的渠道 id（缺密钥时提示用）
    /** 这个渠道是从别的设备同步来的（这台设备的密钥要自己填）。 */
    fun channelFromSync(id: String): Boolean = runCatching { JSONArray(_chFromSync.v).let { a -> (0 until a.length()).any { a.optString(it) == id } } }.getOrDefault(false)

    private fun applySettings(doc: MetaDoc) {
        for (r in doc.settings) if (!r.deleted && !r.key.contains(':')) syncedItems[r.key]?.let { if (it.get() != r.value) it.put(r.value) }
        // 渠道：按记录重建；本机的测试结果留着；被删的连密钥一起删
        val chRecs = doc.settings.filter { it.key.startsWith("ch:") }
        if (chRecs.isNotEmpty()) {
            val local = AiChannels.decode(_aiChannels.v)
            val byId = local.associateBy { it.id }
            val recIds = chRecs.map { it.key.removePrefix("ch:") }.toSet()
            val live = chRecs.filter { !it.deleted }.mapNotNull { r -> runCatching { JSONObject(r.value) }.getOrNull()?.let { o -> o to r } }
                .sortedWith(compareBy({ it.first.optInt("pos") }, { it.second.key }))
                .mapNotNull { (o, _) ->
                    val c = AiChannels.decode(JSONArray().put(o).toString()).firstOrNull() ?: return@mapNotNull null
                    val old = byId[c.id]
                    c.copy(ok = old?.ok, latencyMs = old?.latencyMs ?: 0L, error = old?.error ?: "")
                }
            val list = live + local.filter { it.id !in recIds }
            for (r in chRecs) if (r.deleted) { val id = r.key.removePrefix("ch:"); if (byId.containsKey(id)) runCatching { secure.edit().remove("aiKey:$id").apply() } }
            val enc = AiChannels.encode(list)
            if (enc != _aiChannels.v) _aiChannels.setRaw(enc)
            val newIds = live.map { it.id }.filter { it !in byId }
            if (newIds.isNotEmpty()) {
                val a = runCatching { JSONArray(_chFromSync.v) }.getOrDefault(JSONArray())
                newIds.forEach { a.put(it) }
                _chFromSync.setRaw(a.toString())
            }
            _aiKeyVersion++
        }
        // 笔记本映射：按记录重建，本机还没记录的留着
        val nbRecs = doc.settings.filter { it.key.startsWith("nb:") }
        if (nbRecs.isNotEmpty()) {
            val map = runCatching { JSONObject(_nbMap.v) }.getOrDefault(JSONObject()); val meta = runCatching { JSONObject(_nbMeta.v) }.getOrDefault(JSONObject())
            for (r in nbRecs) {
                val sid = r.key.removePrefix("nb:")
                val o = if (r.deleted) null else runCatching { JSONObject(r.value) }.getOrNull()
                val nb = o?.opt("nb")?.takeIf { it != JSONObject.NULL }; val mt = o?.opt("meta")?.takeIf { it != JSONObject.NULL }
                if (nb != null) map.put(sid, nb) else map.remove(sid)
                if (mt != null) meta.put(sid, mt) else meta.remove(sid)
            }
            if (map.toString() != _nbMap.v) _nbMap.setRaw(map.toString())
            if (meta.toString() != _nbMeta.v) _nbMeta.setRaw(meta.toString())
        }
    }

    /** 在 [f] 里读改科目/考试时不让别处同时改（同步合并用）。 */
    fun <T> withMetaLock(f: () -> T): T = synchronized(metaLock) { f() }

    init {
        // 0.1.x 只有一场考试（examDate/examName/examSubjects）→ 迁移成考试列表里的一场
        if (!_examsMigrated.v) {
            if (examsJson.isEmpty() && examEnabled && examDate > 0L) {
                examsJson = Exam.encode(listOf(Exam("legacy", examName.ifBlank { "考试" }, examDate, examSubjects, examStart)))
            }
            _examsMigrated.set(true)
        }
        // 旧版本写死的默认账号：未登录时清空，登录时自己选（已登录的不动）
        if (!signedIn && (account == OLD_DEFAULT_ACCOUNT || account == OLD_DEFAULT_ACCOUNT_2)) account = ""
        // notebooklm.google.com 已 301 到 notebook.google.com
        if (notebookUrlTemplate == OLD_NB_URL) notebookUrlTemplate = DEFAULT_NB_URL
        runCatching { migrateAi() }
        // 0.5.4：升级后第一次启动，把以前就有的设置（改过的固定项、渠道、笔记本映射）记成 updatedAt = 0
        runCatching {
            synchronized(metaLock) {
                val d = MetaSync.withLegacySettings(metaDoc(), syncedSettings(), settingDefaults())
                val enc = MetaSync.encode(d)
                if (enc != _meta.v) _meta.set(enc)
            }
        }
    }
}
