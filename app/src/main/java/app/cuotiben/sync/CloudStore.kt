package app.cuotiben.sync

/**
 * 0.5.0 多云同步：同步逻辑（后写为准、墓碑、图片）只认这个接口，各存储后端各实现一份。
 *
 * - [CloudFile.id]：后端里定位这个文件的东西（Drive 是 fileId；WebDAV / 百度网盘是实际文件名）。
 * - [CloudFile.name]：逻辑文件名，各后端一致：`q_<id>.json`、`img_<key>.jpg`、`f_<id>.json`、`fimg_<id>.jpg`。
 * - [CloudFile.updatedAt]：这份记录的修改时间（毫秒），后写为准就比它。图片不需要（内容按 key 不变）。
 */
data class CloudFile(val id: String, val name: String, val updatedAt: Long)

interface CloudStore {
    fun list(): List<CloudFile>
    fun download(id: String): ByteArray
    /** 新建或覆盖。[existingId] 是上次的 id（可能已过期）。返回新的 id。 */
    fun put(existingId: String?, name: String, mime: String, data: ByteArray, updatedAt: Long): String
    /** 删除；不存在不算错。 */
    fun delete(id: String)
}

/** 0.4.0 及以前的名字（测试和旧代码里还在用）。 */
typealias DriveApi = CloudStore
typealias DriveFile = CloudFile

/**
 * 只会按文件名读写一个文件夹的后端（WebDAV、百度网盘）：没有地方放自定义属性，
 * 所以由 [VersionedStore] 把修改时间编进文件名。
 */
interface FolderStore {
    /** 文件夹里的文件名（不含子文件夹）。文件夹还不存在时返回空。 */
    fun names(): List<String>
    fun get(name: String): ByteArray
    fun putFile(name: String, data: ByteArray, mime: String)
    /** 删除；不存在不算错。 */
    fun remove(name: String)
}

/**
 * 把 [FolderStore] 包成 [CloudStore]：JSON 记录存成 `q_<id>@<updatedAt>.json`，列文件时就能读出修改时间，
 * 不用额外的索引文件（两台手机同时写也不会互相盖掉索引）。图片按原名存（内容不变）。
 * 同一条记录有多个版本时（另一台手机刚写了、旧的还没删）只认最新的，旧的在下次写时顺手删掉。
 */
class VersionedStore(private val folder: FolderStore) : CloudStore {
    /** 逻辑名 → 云端所有版本的实际文件名（最近一次 [list] 的结果，[put] 时更新）。 */
    private val versions = HashMap<String, MutableSet<String>>()

    override fun list(): List<CloudFile> {
        versions.clear()
        val best = HashMap<String, CloudFile>()
        for (actual in folder.names()) {
            val (name, ts) = decode(actual)
            versions.getOrPut(name) { LinkedHashSet() }.add(actual)
            val cur = best[name]
            if (cur == null || ts > cur.updatedAt) best[name] = CloudFile(actual, name, ts)
        }
        return best.values.sortedBy { it.name }
    }

    override fun download(id: String): ByteArray = folder.get(id)

    override fun put(existingId: String?, name: String, mime: String, data: ByteArray, updatedAt: Long): String {
        val actual = encode(name, updatedAt)
        folder.putFile(actual, data, mime)
        val stale = (listOfNotNull(existingId) + versions[name].orEmpty()).filter { it != actual && decode(it).first == name }.toSet()
        for (s in stale) runCatching { folder.remove(s) }
        versions[name] = linkedSetOf(actual)
        return actual
    }

    override fun delete(id: String) {
        folder.remove(id)
        versions[decode(id).first]?.remove(id)
    }

    companion object {
        private val VERSIONED = Regex("^(.+)@(\\d{1,19})\\.json$")

        /** 逻辑名 + 修改时间 → 实际文件名。 */
        fun encode(name: String, updatedAt: Long): String =
            if (name.endsWith(".json")) name.removeSuffix(".json") + "@" + updatedAt.coerceAtLeast(0) + ".json" else name

        /** 实际文件名 → (逻辑名, 修改时间)。没带时间的按 0。 */
        fun decode(actual: String): Pair<String, Long> {
            val m = VERSIONED.matchEntire(actual) ?: return actual to 0L
            return (m.groupValues[1] + ".json") to (m.groupValues[2].toLongOrNull() ?: 0L)
        }
    }
}

/** 后端给用户看的出错原因（不含任何密码 / 令牌）。 */
class CloudError(val friendly: String, val retry: Boolean = false, val needAuth: Boolean = false) : java.io.IOException(friendly)
