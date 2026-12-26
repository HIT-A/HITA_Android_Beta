package cn.limpu.hita.data.repository

import cn.limpu.hita.feature.timetable.version.*
import com.google.gson.Gson

data class MissingSourceLesson(val fingerprint: String, val firstSeen: Long, val lastSeen: Long, val observations: Int)
/** 上一次明确保留的课次。每次只存最新教务安排与仍在使用的本地安排。 */
data class RetainedLesson(val courseKey: String, val source: MergeLesson, val local: MergeLesson)

data class SourceTimetableState(
    val format: Int = 1,
    val accepted: List<MergeCourse>,
    val observed: List<MergeCourse>,
    val missing: List<MissingSourceLesson> = emptyList(),
    val courseKeys: Map<String, String>? = null,
    val retained: List<RetainedLesson>? = emptyList(), // 旧版 JSON 缺少此字段
)
data class SourceTimetableEvaluation(val state: SourceTimetableState, val updates: List<PendingCourseUpdate>)

/** Source-to-source comparison. Local user edits never participate in detection. */
object SourceTimetableDiff {
    private val gson = Gson()
    fun evaluate(
        state: SourceTimetableState?, incoming: List<MergeCourse>, now: Long,
        owner: String, timetableId: String, termId: String,
    ): SourceTimetableEvaluation {
        if (state == null) return SourceTimetableEvaluation(SourceTimetableState(accepted = incoming, observed = incoming,
            courseKeys = incoming.associate { it.subjectId to courseKey(it, incoming) }), emptyList())
        // Retain identity when metadata later supplies a course code. UUIDs rebuilt by a source
        // can still match through a unique code; two distinct teaching units must stay separate.
        val keys = state.courseKeys.orEmpty().toMutableMap()
        state.accepted.forEach { keys.putIfAbsent(it.subjectId, courseKey(it, state.accepted)) }
        incoming.forEach { course -> keys.getOrPut(course.subjectId) {
            val code = course.code?.trim().orEmpty()
            val match = state.accepted.singleOrNull { code.isNotEmpty() && it.code?.trim() == code }
                ?.takeIf { incoming.count { it.code?.trim() == code } == 1 }
            match?.let { keys.getValue(it.subjectId) } ?: courseKey(course, incoming)
        } }
        val before = lessons(state.accepted, keys)
        val after = lessons(incoming, keys)
        val changes = TimetableVersionDiff.compare(before, after).changes
        val oldMissing = state.missing.associateBy { it.fingerprint }
        val missing = mutableListOf<MissingSourceLesson>()
        val updates = mutableListOf<PendingCourseUpdate>()
        changes.groupBy { checkNotNull(it.before ?: it.after).courseKey }.forEach { (key, group) ->
            val old = state.accepted.firstOrNull { keys[it.subjectId] == key }
            val next = incoming.firstOrNull { keys[it.subjectId] == key } ?: requireNotNull(old).copy(lessons = emptyList())
            val occurrences = mutableMapOf<String, Int>()
            val rows = group.mapNotNull { change ->
                val a = change.before?.toMerge()
                val b = change.after?.toMerge()
                val kind = when (change.kind) {
                    VersionChangeKind.MOVED -> PendingChangeKind.LESSON_MOVED
                    VersionChangeKind.ADDED -> PendingChangeKind.LESSON_ADDED
                    VersionChangeKind.REMOVED -> PendingChangeKind.LESSON_REMOVED
                    VersionChangeKind.DETAILS -> PendingChangeKind.LESSON_DETAILS
                }
                val occurrenceKey = gson.toJson(listOf(kind, a, b))
                val index = occurrences.getOrDefault(occurrenceKey, 0)
                occurrences[occurrenceKey] = index + 1
                val fingerprint = CourseChangeConfirm.fingerprint("$owner|$timetableId|$termId|$key", kind,
                    index.toString(), a?.let(gson::toJson).orEmpty(), b?.let(gson::toJson).orEmpty())
                if (kind == PendingChangeKind.LESSON_REMOVED) {
                    val previous = oldMissing[fingerprint]
                    val record = if (previous == null) MissingSourceLesson(fingerprint, now, now, 1)
                        else previous.copy(lastSeen = now, observations = previous.observations + if (now > previous.lastSeen) 1 else 0)
                    missing += record
                    if (record.observations < TimetableRefreshMergePolicy.DECISION_OBSERVATIONS ||
                        now - record.firstSeen < TimetableRefreshMergePolicy.DECISION_WINDOW_MILLIS) return@mapNotNull null
                }
                PendingChangeRow(fingerprint, key, next.name, kind, index.toString(), 0,
                    b?.fromNumber ?: a?.fromNumber ?: 0, b?.lastNumber ?: a?.lastNumber ?: 0,
                    a?.let(gson::toJson).orEmpty(), b?.let(gson::toJson).orEmpty(), a, b)
            }
            if (rows.isNotEmpty()) updates += PendingCourseUpdate(termId, timetableId, key,
                old?.subjectId ?: next.subjectId, next.name, old == null, old, next, rows, owner)
        }
        return SourceTimetableEvaluation(state.copy(observed = incoming, missing = missing, courseKeys = keys), updates)
    }

    /** 先比较两次教务记录，再为已明确保留的课次生成本地操作。只读检查不写本地课程。 */
    internal fun compareForImport(
        state: SourceTimetableState?, incoming: List<MergeCourse>, now: Long,
        owner: String, table: String, term: String, local: List<MergeCourse>, ignored: Set<String>,
    ): SourceTimetableEvaluation {
        val result = evaluate(state, incoming, now, owner, table, term)
        if (state == null) return result
        val bySubject = local.associate { it.subjectId to it.lessons }
        val retained = restoreRetained(state, owner, table, term, bySubject, ignored)
        return compareWithLocal(result.state.copy(retained = retained), result.updates, bySubject)
    }

    /** 首次处理旧提醒也走同一套转换；只使用当时已确认的差异，不增加缺课观察次数。 */
    internal fun compareWithLocal(
        state: SourceTimetableState, changes: List<PendingCourseUpdate>,
        bySubject: Map<String, List<MergeLesson>>,
    ): SourceTimetableEvaluation {
        val matches = state.retained.orEmpty().groupBy { it.courseKey }
        val aligned = mutableSetOf<String>()
        val pending = changes.mapNotNull { update ->
            val actual = bySubject[update.subjectId].orEmpty()
            val previous = update.local?.lessons.orEmpty()
            val next = update.incoming.lessons
            // 即使旧版已经清除了忽略记录，整门课的内容和数量都相同就不需要再提醒。
            // 只处理调课和详情，不跳过缺课的观察期，也不推断增删课次。
            if (previous.size == next.size && update.rows.all { it.beforeLesson != null && it.afterLesson != null } &&
                sameLessons(actual, next)) {
                update.rows.mapTo(aligned) { it.fingerprint }
                return@mapNotNull null
            }
            // 不按相近时间猜测。手动编辑、删除、同课重复课次都不能借用另一次保留。
            val links = matches[update.courseKey].orEmpty()
            val verified = links.filter { link ->
                previous.count { it == link.source } == 1 && link.local !in previous &&
                    actual.count { it == link.local } == 1 && link.source !in actual &&
                    links.count { it.local == link.local || it.source == link.source } == 1
            }.associate { it.source to it.local }
            // 原来保留了周三、拒绝周五。若周五仍在且周三重新出现，周三已经有了，
            // 用户实际缺少的是周五。只在来源和本地都能唯一匹配时改写目标。
            val returned = verified.filter { (source, kept) ->
                next.count { it == source } == 1 && next.count { it == kept } == 1
            }.entries.associate { (source, kept) -> kept to source }
            // 同周有多次调课时，教务差异可能把撤回拆为“加回原课”和“缺少新课”。
            // 原课本就在本地。先保留缺课观察期，待删除确认后同时结清两条教务差异。
            val reversions = mutableSetOf<String>()
            val combined = mutableMapOf<String, PendingChangeRow>()
            for ((source, kept) in verified) {
                if (source in next || next.count { it == kept } != 1) continue
                val added = update.rows.singleOrNull { it.beforeLesson == null && it.afterLesson == kept } ?: continue
                val removed = update.rows.singleOrNull { it.beforeLesson == source }
                val changed = removed?.afterLesson
                if (changed != null) {
                    // “周三加回”和“周五换教室”只能一起处理。本地已有周三，实际只需新增换过教室的周五。
                    if (changed !in actual && next.count { it == changed } == 1) {
                        combined[added.fingerprint] = added.copy(
                            afterLesson = changed, after = removed.after, fromNumber = changed.fromNumber,
                            lastNumber = changed.lastNumber, sourceBeforeLesson = source, sourceAfterLesson = kept,
                            fingerprint = added.fingerprint + "\u001f" + removed.fingerprint,
                            sourceFingerprint = added.fingerprint,
                        )
                        reversions += removed.fingerprint
                    }
                    continue
                }
                reversions += added.fingerprint
                if (removed != null) {
                    reversions += removed.fingerprint
                    aligned += added.fingerprint
                    aligned += removed.fingerprint
                }
            }
            var conflict = combined.isNotEmpty()
            val rows = update.rows.mapNotNull row@{ row ->
                if (row.fingerprint in reversions) return@row null
                combined[row.fingerprint]?.let { return@row it }
                val before = row.beforeLesson
                val after = row.afterLesson
                val kept = before?.let(verified::get)
                if (kept != null && after == kept && next.count { it == kept } == 1) {
                    aligned += row.fingerprint
                    return@row null
                }
                val restored = after?.let(returned::get)
                if (kept == null && restored == null) return@row row
                val localBefore = kept ?: before
                val localAfter = restored ?: after
                if ((kept != null && kept in next) ||
                    (localAfter != null && (localAfter in actual || next.count { it == localAfter } != 1))) {
                    conflict = true
                    return@row row
                }
                if (restored != null) conflict = true
                val kind = when {
                    localBefore == null -> PendingChangeKind.LESSON_ADDED
                    localAfter == null -> PendingChangeKind.LESSON_REMOVED
                    localBefore.fromMillis != localAfter.fromMillis || localBefore.toMillis != localAfter.toMillis ->
                        PendingChangeKind.LESSON_MOVED
                    else -> PendingChangeKind.LESSON_DETAILS
                }
                val from = localBefore?.let(gson::toJson).orEmpty()
                val to = localAfter?.let(gson::toJson).orEmpty()
                val slot = requireNotNull(localAfter ?: localBefore)
                row.copy(beforeLesson = localBefore, before = from, afterLesson = localAfter, after = to, kind = kind,
                    fromNumber = slot.fromNumber, lastNumber = slot.lastNumber,
                    sourceBeforeLesson = before.takeIf { kept != null },
                    sourceAfterLesson = after.takeIf { restored != null }, sourceFingerprint = row.fingerprint,
                    fingerprint = row.fingerprint + "\u001f" + from + if (restored != null) "\u001f" + to else "")
            }
            val expected = previous.map { verified[it] ?: it }
            val preview = actual.toMutableList()
            rows.forEach { it.beforeLesson?.let(preview::remove) }
            rows.mapNotNullTo(preview) { it.afterLesson }
            update.copy(rows = rows, localChanged = conflict || update.local != null && !sameLessons(actual, expected) ||
                CourseChangeConfirm.introducesOverlap(actual, next, preview))
                .takeIf { rows.isNotEmpty() }
        }
        val advanced = if (aligned.isEmpty()) state else resolve(state, changes, aligned)
        return SourceTimetableEvaluation(advanced, pending)
    }

    private fun sameLessons(a: List<MergeLesson>, b: List<MergeLesson>) =
        a.size == b.size && a.groupingBy { it }.eachCount() == b.groupingBy { it }.eachCount()

    // 旧版可能先处理已有提醒，也可能先刷新。两个入口都只接受账号、课表、学期和课次完全匹配的忽略记录。
    internal fun restoreRetained(
        state: SourceTimetableState, owner: String, table: String, term: String,
        local: Map<String, List<MergeLesson>>, ignored: Set<String>,
    ): List<RetainedLesson> {
        state.retained?.let { return it }
        if (ignored.isEmpty()) return emptyList()
        val courses = state.accepted.map { it.copy(lessons = local[it.subjectId].orEmpty()) }
        val prior = state.copy(accepted = courses, missing = emptyList())
        val previous = evaluate(prior, state.accepted, 0L, owner, table, term)
        return previous.updates.flatMap { update ->
            update.rows.filter { it.fingerprint in ignored }.mapNotNull { it.retention() }
        }
    }

    private fun PendingChangeRow.retention(): RetainedLesson? {
        val local = beforeLesson ?: return null
        val source = afterLesson ?: return null
        return RetainedLesson(courseKey, source, local)
    }

    /** Applying or explicitly ignoring a proposal advances only those source occurrences. */
    fun resolve(
        state: SourceTimetableState, updates: List<PendingCourseUpdate>, handled: Set<String>,
        kept: Set<String> = emptySet(),
    ): SourceTimetableState {
        val accepted = state.accepted.toMutableList()
        val retained = state.retained.orEmpty().toMutableList()
        updates.forEach { update ->
            val rows = update.rows.filter { it.fingerprint in handled && it.isOccurrenceChange() }
            if (rows.isEmpty()) return@forEach
            val index = accepted.indexOfFirst { (state.courseKeys.orEmpty()[it.subjectId] ?: courseKey(it, accepted)) == update.courseKey }
            val current = accepted.getOrNull(index)
            val sourceRows = rows.flatMap { row ->
                val source = row.sourceBeforeLesson ?: row.beforeLesson
                retained.removeAll {
                    it.courseKey == update.courseKey && (it.source == source ||
                        (row.sourceAfterLesson != null && it.local == row.sourceAfterLesson && it.source == row.afterLesson))
                }
                val raw = row.copy(beforeLesson = source, afterLesson = row.sourceAfterLesson ?: row.afterLesson,
                    sourceBeforeLesson = null, sourceAfterLesson = null)
                if (row.beforeLesson == null && source != null && row.sourceAfterLesson != null) {
                    // 本地一条新增对应两条教务变化，必须同时结清，不能只记住其中一条。
                    listOf(raw.copy(beforeLesson = null), raw.copy(afterLesson = row.afterLesson))
                } else listOf(raw)
            }
            val patched = CourseChangeConfirm.applyRows(current, update.incoming, handled, sourceRows)
            rows.filter { it.fingerprint in kept }.mapNotNullTo(retained) { it.retention() }
            if (index >= 0) accepted.removeAt(index)
            if (patched != null && patched.lessons.isNotEmpty()) accepted += patched
        }
        val resolved = updates.flatMap { it.rows }.filter { it.fingerprint in handled }
            .mapTo(hashSetOf()) { it.sourceFingerprint ?: it.fingerprint }
        return state.copy(accepted = accepted, retained = retained, missing = state.missing.filterNot { it.fingerprint in resolved })
    }

    private fun courseKey(course: MergeCourse, courses: List<MergeCourse>): String {
        val code = course.code?.trim().orEmpty()
        return if (code.isNotEmpty() && courses.count { it.code?.trim() == code } == 1) "code:$code"
            else "subject:${course.subjectId}"
    }
    private fun lessons(courses: List<MergeCourse>, keys: Map<String, String>) = courses.flatMap { course ->
        course.lessons.map { lesson -> VersionLesson("", keys.getValue(course.subjectId), lesson.name, "EAS_IMPORT",
            lesson.fromMillis, lesson.toMillis, lesson.place, lesson.teacher, lesson.fromNumber, lesson.lastNumber, lesson.weekOfTerm) }
    }.sortedWith(compareBy({ it.courseKey }, { it.start }, { it.end }, { it.place }, { it.teacher }))
    private fun VersionLesson.toMerge() = MergeLesson(name, place, teacher, start, end, period, length, week)
}

fun PendingChangeRow.isOccurrenceChange() = kind in setOf(PendingChangeKind.LESSON_MOVED,
    PendingChangeKind.LESSON_ADDED, PendingChangeKind.LESSON_REMOVED, PendingChangeKind.LESSON_DETAILS)
