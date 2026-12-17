package app.cuotiben.data

import app.cuotiben.ui.components.Art

/** 学科 → 固定图版底色（0..5 为六种哑光底，6 为暖黑）与线描。 */
object Subjects {
    val defaults = listOf("数学", "语文", "英语", "物理", "化学", "生物", "历史", "地理", "政治", "其他")
    private val fixed = mapOf(
        "数学" to 0, "语文" to 1, "物理" to 2, "化学" to 3, "英语" to 4, "生物" to 5,
        "历史" to 1, "地理" to 2, "政治" to 3, "其他" to 6,
    )
    fun plateIndex(s: String): Int = fixed[s] ?: (Math.floorMod(s.hashCode(), 6))
    fun art(s: String): Art = when (s) {
        "数学" -> Art.Ruler; "语文" -> Art.Scroll; "英语" -> Art.Book; "物理" -> Art.Atom
        "化学" -> Art.Flask; "生物" -> Art.Leaf; "地理" -> Art.Globe; "历史" -> Art.Scroll
        else -> Art.Pencil
    }
}

fun splitList(s: String): List<String> = s.split(',', '，', '、', ';', '；').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
fun joinList(l: List<String>): String = l.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")
