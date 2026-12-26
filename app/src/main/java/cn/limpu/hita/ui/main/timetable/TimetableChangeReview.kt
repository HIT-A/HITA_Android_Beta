package cn.limpu.hita.ui.main.timetable

import cn.limpu.hita.data.repository.MergeLesson
import cn.limpu.hita.data.repository.PendingChangeRow
import cn.limpu.hita.data.repository.PendingCourseUpdate
import cn.limpu.hita.data.repository.isOccurrenceChange

internal val PendingChangeRow.previouslyKept: Boolean
    get() = sourceBeforeLesson != null || sourceAfterLesson != null

/** 每个 update 已限定账号、课表、学期和课程。分组只用于显示，提交仍按原始课次指纹。 */
internal class TimetableChangeReview(
    updates: List<PendingCourseUpdate>,
    private val choices: MutableMap<Pair<String, Boolean>, Boolean>,
) {
    val courses = updates.mapNotNull { update ->
        val rows = update.rows.filter { it.isOccurrenceChange() }
        if (rows.isEmpty()) null else CourseChanges(update.name, rows, update.localChanged)
    }
    val rows = courses.flatMap { it.rows }
    private val individual = courses.flatMap { course ->
        course.rows.filter { course.conflict || it.previouslyKept }
    }.mapTo(hashSetOf()) { it.fingerprint }
    val ordinary = rows.filterNot { it.fingerprint in individual }

    private fun key(row: PendingChangeRow) = row.fingerprint to (row.fingerprint in individual)
    fun selection(row: PendingChangeRow): Boolean? = choices[key(row)]

    // 同课次从普通变成冲突再变回普通时，先前的批量选择不能重新生效。
    fun discardStaleChoices() {
        if (choices.isEmpty()) return
        val valid = rows.mapTo(hashSetOf(), ::key)
        choices.keys.filterNot { it in valid }.forEach { choices.remove(it) }
    }

    fun clear() = choices.clear()

    fun choose(group: List<PendingChangeRow>, value: Boolean?) {
        group.forEach { row ->
            if (value == null) choices.remove(key(row))
            else if (group.size == 1 || row.fingerprint !in individual) choices[key(row)] = value
        }
    }

    fun selected(value: Boolean) = rows.filter { selection(it) == value }.mapTo(linkedSetOf()) { it.fingerprint }
}

internal class CourseChanges(
    val name: String,
    val rows: List<PendingChangeRow>,
    val conflict: Boolean,
) {
    val groups: List<List<PendingChangeRow>> = buildList<MutableList<PendingChangeRow>> {
        for (row in rows.sortedBy { (it.beforeLesson ?: it.afterLesson)?.fromMillis }) {
            val group = if (conflict || row.previouslyKept) null else firstOrNull {
                val last = it.last()
                !last.previouslyKept && last.kind == row.kind &&
                    nextWeek(last.beforeLesson, row.beforeLesson) && nextWeek(last.afterLesson, row.afterLesson)
            }
            if (group == null) add(mutableListOf(row)) else group.add(row)
        }
    }
}

// 只有前后两侧都恰好相隔一周、其余字段完全相同时才能共用一张对照表。
// 周次不明、隔周课、跨周偏移不同或教师不同都单独展示。
private fun nextWeek(a: MergeLesson?, b: MergeLesson?): Boolean {
    if (a == null || b == null) return a == b
    if (a.weekOfTerm <= 0 || b.weekOfTerm != a.weekOfTerm + 1) return false
    val week = 7 * 24 * 60 * 60 * 1000L
    return a.copy(fromMillis = a.fromMillis + week, toMillis = a.toMillis + week, weekOfTerm = b.weekOfTerm) == b
}
