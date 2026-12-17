package app.cuotiben.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** 设置：普通项在 SharedPreferences，API Key 在 EncryptedSharedPreferences。均为 Compose 可观察状态。 */
class Prefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure: SharedPreferences = openSecure(ctx)

    companion object {
        const val DEFAULT_ACCOUNT = "422537976xingjunyue@gmail.com"
        /** OAuth 所在 GCP 项目（项目号 536250600386），作为 x-goog-user-project 默认值 */
        const val DEFAULT_GCP_PROJECT = "cuotiben-518008"
        const val DEFAULT_NB_URL = "https://notebook.google.com/notebook/{id}"
        private const val OLD_NB_URL = "https://notebooklm.google.com/notebook/{id}"
        private const val OLD_DEFAULT_ACCOUNT = "orlando422537976@gmail.com"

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

    private inner class S(private val k: String, d: String) {
        var v by mutableStateOf(sp.getString(k, d) ?: d)
        fun set(x: String) { v = x; sp.edit().putString(k, x).apply() }
    }
    private inner class B(private val k: String, d: Boolean) {
        var v by mutableStateOf(sp.getBoolean(k, d))
        fun set(x: Boolean) { v = x; sp.edit().putBoolean(k, x).apply() }
    }
    private inner class L(private val k: String, d: Long) {
        var v by mutableStateOf(sp.getLong(k, d))
        fun set(x: Long) { v = x; sp.edit().putLong(k, x).apply() }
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

    private val _nbEnabled = B("nbEnabled", false)
    var notebookEnabled: Boolean get() = _nbEnabled.v; set(x) = _nbEnabled.set(x)
    private val _nbAuthorized = B("nbAuthorized", false)
    var notebookAuthorized: Boolean get() = _nbAuthorized.v; set(x) = _nbAuthorized.set(x)
    private val _gcp = S("gcpProject", DEFAULT_GCP_PROJECT)
    var gcpProject: String get() = _gcp.v; set(x) = _gcp.set(x.trim())
    private val _nbUrl = S("nbUrl", DEFAULT_NB_URL)
    var notebookUrlTemplate: String get() = _nbUrl.v; set(x) = _nbUrl.set(x.trim())
    // —— 科目（用户自管；id 不变，名字可改）——
    private val _subjects = S("subjects", "") // JSON [{id,name}]；空串 = 还没初始化
    var subjectsJson: String get() = _subjects.v; set(x) = _subjects.set(x)
    val subjects: List<Subject> get() = Subjects.decode(subjectsJson)
    private val _subjectsSetup = B("subjectsSetup", false) // 全新安装的一次性课程勾选已完成
    var subjectsSetupDone: Boolean get() = _subjectsSetup.v; set(x) = _subjectsSetup.set(x)
    private val _lastSubject = S("lastSubject", "")
    var lastSubjectId: String get() = _lastSubject.v; set(x) = _lastSubject.set(x)
    private val _nbById = B("nbById", false) // 笔记本映射已从「学科名」迁到「科目 id」
    var notebookKeyedById: Boolean get() = _nbById.v; set(x) = _nbById.set(x)

    private val _nbMap = S("nbMap", "{}") // 科目 id → 当前（最新）笔记本 name
    var notebookMap: String get() = _nbMap.v; set(x) = _nbMap.set(x)
    private val _nbMeta = S("nbMeta", "{}") // 科目 id → {idx, count}：第几本、已有来源数
    var notebookMeta: String get() = _nbMeta.v; set(x) = _nbMeta.set(x)
    private val _nbError = S("nbError", "")
    var notebookError: String get() = _nbError.v; set(x) = _nbError.set(x)
    private val _freeChats = S("freeChats", "[]") // 「助手」栏随手问的元数据（见 FreeChat）
    var freeChatsJson: String get() = _freeChats.v; set(x) = _freeChats.set(x)
    private val _lastAsk = S("lastAsk", "")
    var lastAskId: String get() = _lastAsk.v; set(x) = _lastAsk.set(x)

    private val _remind = B("remind", true)
    var reminderEnabled: Boolean get() = _remind.v; set(x) = _remind.set(x)
    private val _remindMin = L("remindMin", 20L * 60)
    var reminderMinuteOfDay: Long get() = _remindMin.v; set(x) = _remindMin.set(x)
    private val _darkFollow = B("darkFollow", false)
    var darkFollowSystem: Boolean get() = _darkFollow.v; set(x) = _darkFollow.set(x)

    /** 不支持工具调用（function calling）的「接口地址|模型」：助手对它们只聊天，不操作 App。 */
    private val _aiNoTools = S("aiNoTools", "[]")
    var aiNoToolsJson: String get() = _aiNoTools.v; set(x) = _aiNoTools.set(x)
    private val _aiBase = S("aiBase", "")
    var aiBaseUrl: String get() = _aiBase.v; set(x) = _aiBase.set(x.trim().trimEnd('/'))
    private val _aiModel = S("aiModel", "")
    var aiModel: String get() = _aiModel.v; set(x) = _aiModel.set(x.trim())
    private val _aiVision = B("aiVision", true)
    var aiVision: Boolean get() = _aiVision.v; set(x) = _aiVision.set(x)
    private val _aiAutoSubject = B("aiAutoSubject", true)
    var aiAutoSubject: Boolean get() = _aiAutoSubject.v; set(x) = _aiAutoSubject.set(x)
    private val _aiAutoTag = B("aiAutoTag", true)
    var aiAutoTag: Boolean get() = _aiAutoTag.v; set(x) = _aiAutoTag.set(x)
    private var _aiKeySet by mutableStateOf(runCatching { secure.getString("aiKey", null) }.getOrNull()?.isNotEmpty() == true)
    val aiKeySet: Boolean get() = _aiKeySet
    fun aiKey(): String = runCatching { secure.getString("aiKey", "") }.getOrNull() ?: ""
    fun setAiKey(k: String) { runCatching { secure.edit().putString("aiKey", k.trim()).apply() }; _aiKeySet = k.isNotBlank() }
    val secureAvailable get() = true
    val aiConfigured: Boolean get() = aiBaseUrl.startsWith("http") && aiModel.isNotEmpty() && aiKeySet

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
    var examsJson: String get() = _exams.v; set(x) = _exams.set(x)
    val exams: List<Exam> get() = Exam.decode(examsJson)
    private val _examsMigrated = B("examsMigrated", false)

    // —— 0.2.0：连续答对几次自动归档（0 = 不自动归档）——
    private val _archiveAfter = L("archiveAfter", 3L)
    var archiveAfter: Int get() = _archiveAfter.v.toInt(); set(x) = _archiveAfter.set(x.coerceIn(0, 20).toLong())

    init {
        // 0.1.x 只有一场考试（examDate/examName/examSubjects）→ 迁移成考试列表里的一场
        if (!_examsMigrated.v) {
            if (examsJson.isEmpty() && examEnabled && examDate > 0L) {
                examsJson = Exam.encode(listOf(Exam("legacy", examName.ifBlank { "考试" }, examDate, examSubjects, examStart)))
            }
            _examsMigrated.set(true)
        }
        // 旧版本的默认账号：未登录时迁移到新默认账号（已登录的不动）
        if (account == OLD_DEFAULT_ACCOUNT && !signedIn) account = DEFAULT_ACCOUNT
        // notebooklm.google.com 已 301 到 notebook.google.com
        if (notebookUrlTemplate == OLD_NB_URL) notebookUrlTemplate = DEFAULT_NB_URL
    }
}
