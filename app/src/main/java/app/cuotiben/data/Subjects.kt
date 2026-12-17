package app.cuotiben.data

import app.cuotiben.ui.components.Art
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** 一门科目：id 永远不变（笔记本、题目都按 id 挂），名字可以随时改。 */
data class Subject(val id: String, val name: String)

/**
 * 科目：用户自己管理（我的 › 科目管理）。这里只放纯逻辑：预设、颜色/线描、列表的增删改排。
 * 存储在 [Prefs.subjectsJson]，由 [Repo] 负责持久化并同步改题目。
 */
object Subjects {
    /** 全新安装时的一次性勾选：大学常见课程。 */
    val universityPresets = listOf("高等数学", "线性代数", "概率论与数理统计", "大学物理", "大学英语", "程序设计", "思政", "其他")

    /** 旧版（高中）默认学科，只用于老用户迁移时的排序。 */
    private val legacyOrder = listOf("数学", "语文", "英语", "物理", "化学", "生物", "历史", "地理", "政治", "其他")

    /** 常见科目给一个好看的固定底色；其余名字按稳定哈希落到调色板上。下标 = 调色板位置，最后一格是暖黑。 */
    private val fixed = mapOf(
        "数学" to 0, "语文" to 1, "物理" to 2, "化学" to 3, "英语" to 4, "生物" to 5,
        "历史" to 1, "地理" to 2, "政治" to 3, "其他" to 6,
        "高等数学" to 0, "线性代数" to 3, "概率论与数理统计" to 5, "大学物理" to 2,
        "大学英语" to 4, "程序设计" to 1, "思政" to 6,
    )

    /** 默认调色板大小：Tokens.kt 里 6 种哑光底 + 1 种暖黑。 */
    const val DEFAULT_PALETTE = 7

    /** FNV-1a 32 位（UTF-8）：与 JVM/进程/设备无关的稳定哈希。 */
    fun stableHash(s: String): Int {
        var h = 0x811C9DC5.toInt()
        for (b in s.toByteArray(Charsets.UTF_8)) { h = h xor (b.toInt() and 0xFF); h *= 0x01000193 }
        return h
    }

    /** 任意科目名 → 调色板下标 0 until [paletteSize]（最后一格为暖黑底）。 */
    fun plateIndex(name: String, paletteSize: Int = DEFAULT_PALETTE): Int {
        require(paletteSize > 0)
        val n = name.trim()
        val f = fixed[n]
        return if (f != null && f < paletteSize) f else Math.floorMod(stableHash(n), paletteSize)
    }

    /** 任意科目名 → 线描：按关键词猜，猜不出就用铅笔。 */
    fun art(name: String): Art {
        val n = name.trim()
        fun has(vararg k: String) = k.any { n.contains(it, ignoreCase = true) }
        return when {
            has("物理", "力学", "电磁", "光学", "量子", "热学") -> Art.Atom
            has("化学", "化工", "材料") -> Art.Flask
            has("生物", "生理", "医", "解剖", "生命", "生态") -> Art.Leaf
            has("地理", "地质", "天文", "环境") -> Art.Globe
            has("英语", "外语", "日语", "法语", "德语", "俄语", "english", "文学", "阅读", "写作") -> Art.Book
            has("数学", "代数", "几何", "微积分", "概率", "统计", "数值", "离散", "math", "运筹") -> Art.Ruler
            has("语文", "历史", "政治", "思政", "马克思", "毛概", "近代史", "法", "哲学", "军事", "经济", "管理") -> Art.Scroll
            else -> Art.Pencil
        }
    }

    // ———————— 列表编码 ————————

    fun decode(json: String): List<Subject> {
        if (json.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Subject>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id"); val name = o.optString("name").trim()
            if (id.isNotEmpty() && name.isNotEmpty() && out.none { it.id == id }) out += Subject(id, name)
        }
        return out
    }

    fun encode(list: List<Subject>): String =
        JSONArray().apply { list.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) } }.toString()

    // ———————— 纯函数：增删改排 ————————

    fun norm(name: String) = name.trim().replace(Regex("\\s+"), " ")

    fun findByName(list: List<Subject>, name: String): Subject? { val n = norm(name); return list.firstOrNull { it.name == n } }

    /** 按名字生成的 id：两台设备各自迁移同名科目会得到同一个 id；被占用（例如改过名的旧科目）时退回随机 id。 */
    fun idFor(name: String, taken: Collection<String>): String {
        val d = MessageDigest.getInstance("SHA-1").digest(norm(name).toByteArray(Charsets.UTF_8))
        val id = "s-" + d.take(6).joinToString("") { "%02x".format(it) }
        return if (id !in taken) id else "s-" + UUID.randomUUID().toString().replace("-", "").take(12)
    }

    /** 加一门（名字已存在就返回原来的那门）。 */
    fun add(list: List<Subject>, name: String): Pair<List<Subject>, Subject> {
        val n = norm(name)
        require(n.isNotEmpty()) { "科目名不能为空" }
        findByName(list, n)?.let { return list to it }
        val s = Subject(idFor(n, list.map { it.id }), n)
        return (list + s) to s
    }

    /** 改名；新名字和别的科目重名时返回 null。 */
    fun rename(list: List<Subject>, id: String, newName: String): List<Subject>? {
        val n = norm(newName)
        if (n.isEmpty() || list.none { it.id == id }) return null
        if (list.any { it.name == n && it.id != id }) return null
        return list.map { if (it.id == id) it.copy(name = n) else it }
    }

    /** 上移（delta = -1）或下移（+1）。 */
    fun move(list: List<Subject>, id: String, delta: Int): List<Subject> {
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return list
        val j = (i + delta).coerceIn(0, list.lastIndex)
        if (i == j) return list
        return list.toMutableList().apply { add(j, removeAt(i)) }
    }

    fun remove(list: List<Subject>, id: String): List<Subject> = list.filterNot { it.id == id }

    /** 老用户迁移：按旧默认顺序排，其余按出现顺序。 */
    fun legacySeed(usedNames: List<String>): List<String> {
        val names = usedNames.map { norm(it) }.filter { it.isNotEmpty() }.distinct()
        return names.sortedBy { n -> legacyOrder.indexOf(n).let { if (it < 0) legacyOrder.size + names.indexOf(n) else it } }
    }
}

fun splitList(s: String): List<String> = s.split(',', '，', '、', ';', '；').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
fun joinList(l: List<String>): String = l.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")
