package app.cuotiben.data

import app.cuotiben.BuildConfig

/** 0.5.0：可选的同步后端（一次用一个）。 */
object Backends {
    const val GDRIVE = "gdrive"
    const val WEBDAV = "webdav"
    const val BAIDU = "baidu"
    val all = listOf(GDRIVE, WEBDAV, BAIDU)

    fun label(id: String): String = when (id) {
        GDRIVE -> "Google Drive"
        WEBDAV -> "坚果云 / WebDAV"
        BAIDU -> "百度网盘"
        else -> id
    }

    /** 百度网盘要开放平台的 AppKey（构建时 -PbaiduAppKey=… 或环境变量 BAIDU_APP_KEY）；没有就显示「即将支持」。 */
    val baiduAvailable: Boolean get() = BuildConfig.BAIDU_APP_KEY.isNotBlank()

    /** 文件名里的 MIME（搬家时用）。 */
    fun mime(name: String): String = if (name.endsWith(".json")) "application/json" else "image/jpeg"
}
