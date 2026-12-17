package app.cuotiben.data

/**
 * 错题页的「书架」：每门科目一本错题本（纯函数，便于测试）。
 *
 * - 题目按科目 id 归本（id 找不到再按名字），所以科目改名后题目仍在原来那本里。
 * - 没有科目、科目是「其他」、或科目已不在列表里的题，统一放进「未分类」，只在有题时出现。
 * - 用户的科目即使还没有题也有一本（点进去就是「拍第一道错题」）。
 */
object Shelf {
    const val UNSORTED = "未分类"
    const val OTHER = "其他"

    /** 一本错题本。[key] 是科目名（未分类为 [UNSORTED]）；[active] 在学题数；[due] 现在要复习的；[archived] 已掌握的。 */
    data class Book(
        val key: String,
        val subjectId: String?,
        val active: Int,
        val due: Int,
        val archived: Int,
        val lastAdded: Long?,
    ) {
        val total: Int get() = active + archived
        val unsorted: Boolean get() = key == UNSORTED
    }

    /** 这道题归哪一本（返回 [Book.key]）。 */
    fun keyOf(q: Question, subjects: List<Subject>): String {
        val s = q.subjectId.takeIf { it.isNotEmpty() }?.let { id -> subjects.firstOrNull { it.id == id } }
            ?: Subjects.findByName(subjects, q.subject)
        val name = s?.name ?: return UNSORTED
        return if (name == OTHER || name.isBlank()) UNSORTED else name
    }

    /** 一本里的题（含已掌握的；在学/已掌握交给 [QFilter.status]）。 */
    fun questionsOf(key: String, qs: List<Question>, subjects: List<Subject>): List<Question> = qs.filter { keyOf(it, subjects) == key }

    /** 书架：按用户的科目顺序，「其他」不单列；最后是「未分类」（有题才出现）。 */
    fun books(qs: List<Question>, subjects: List<Subject>, now: Long): List<Book> {
        val byKey = qs.groupBy { keyOf(it, subjects) }
        fun book(key: String, sid: String?): Book {
            val l = byKey[key].orEmpty()
            val act = l.filter { !it.archived }
            return Book(key, sid, act.size, act.count { it.due <= now }, l.size - act.size, l.maxOfOrNull { it.createdAt })
        }
        val out = subjects.filter { it.name != OTHER }.map { book(it.name, it.id) }.toMutableList()
        if (byKey[UNSORTED].orEmpty().isNotEmpty()) out += book(UNSORTED, subjects.firstOrNull { it.name == OTHER }?.id)
        return out
    }

    /** 本子里的排序：0 最近记的 / 1 先复习的（到期早的在前）/ 2 最早记的。 */
    val sorts = listOf("最近记的", "先复习的", "最早记的")

    fun sort(qs: List<Question>, mode: Int): List<Question> = when (mode) {
        1 -> qs.sortedWith(compareBy<Question> { it.archived }.thenBy { it.due })
        2 -> qs.sortedBy { it.createdAt }
        else -> qs.sortedByDescending { it.createdAt }
    }
}
