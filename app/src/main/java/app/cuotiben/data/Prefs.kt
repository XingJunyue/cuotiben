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
    private val secure: SharedPreferences? = runCatching {
        val key = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            ctx, "secure", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrNull()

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

    private val _account = S("account", "orlando422537976@gmail.com")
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
    private val _gcp = S("gcpProject", "")
    var gcpProject: String get() = _gcp.v; set(x) = _gcp.set(x.trim())
    private val _nbUrl = S("nbUrl", "https://notebooklm.google.com/notebook/{id}")
    var notebookUrlTemplate: String get() = _nbUrl.v; set(x) = _nbUrl.set(x.trim())
    private val _nbMap = S("nbMap", "{}")
    var notebookMap: String get() = _nbMap.v; set(x) = _nbMap.set(x)
    private val _nbError = S("nbError", "")
    var notebookError: String get() = _nbError.v; set(x) = _nbError.set(x)
    private val _lastAsk = S("lastAsk", "")
    var lastAskId: String get() = _lastAsk.v; set(x) = _lastAsk.set(x)

    private val _remind = B("remind", true)
    var reminderEnabled: Boolean get() = _remind.v; set(x) = _remind.set(x)
    private val _remindMin = L("remindMin", 20L * 60)
    var reminderMinuteOfDay: Long get() = _remindMin.v; set(x) = _remindMin.set(x)
    private val _darkFollow = B("darkFollow", false)
    var darkFollowSystem: Boolean get() = _darkFollow.v; set(x) = _darkFollow.set(x)

    private val _aiBase = S("aiBase", "")
    var aiBaseUrl: String get() = _aiBase.v; set(x) = _aiBase.set(x.trim().trimEnd('/'))
    private val _aiModel = S("aiModel", "")
    var aiModel: String get() = _aiModel.v; set(x) = _aiModel.set(x.trim())
    private val _aiVision = B("aiVision", true)
    var aiVision: Boolean get() = _aiVision.v; set(x) = _aiVision.set(x)
    private val _aiAutoTag = B("aiAutoTag", true)
    var aiAutoTag: Boolean get() = _aiAutoTag.v; set(x) = _aiAutoTag.set(x)
    private var _aiKeySet by mutableStateOf(secure?.getString("aiKey", null)?.isNotEmpty() == true)
    val aiKeySet: Boolean get() = _aiKeySet
    fun aiKey(): String = secure?.getString("aiKey", "") ?: ""
    fun setAiKey(k: String) { secure?.edit()?.putString("aiKey", k.trim())?.apply(); _aiKeySet = k.isNotBlank() }
    val secureAvailable get() = secure != null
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
}
