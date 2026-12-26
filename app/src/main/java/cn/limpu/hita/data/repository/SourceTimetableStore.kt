package cn.limpu.hita.data.repository

import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.timetable.TimetableSourceBaselineEntity
import com.google.gson.Gson

/** Called inside the same transaction as import/adoption. Baselines are independent of version retention. */
internal class SourceTimetableStore(private val db: AppDatabase, private val gson: Gson = Gson()) {
    fun state(owner: String, table: String): SourceTimetableState? = db.timetableVersionDao().source(owner, table)?.let(::decode)
    fun decode(source: TimetableSourceBaselineEntity): SourceTimetableState {
        require(source.payload.toByteArray().size <= TimetableVersionStore.MAX_BYTES)
        return requireNotNull(gson.fromJson(source.payload, SourceTimetableState::class.java)).also { state -> require(state.format == 1) }
    }
    fun save(owner: String, table: String, state: SourceTimetableState) {
        val json = gson.toJson(state)
        require(json.toByteArray().size <= TimetableVersionStore.MAX_BYTES) { "课表源数据超过存储容量" }
        db.timetableVersionDao().saveSource(TimetableSourceBaselineEntity(owner, table, json))
    }
    fun resolve(
        updates: List<PendingCourseUpdate>, handled: Set<String>, kept: Set<String>, currentOwner: String,
        ignored: Set<String>,
    ) {
        val scoped = updates.filter { !it.ownerKey.isNullOrBlank() && it.rows.any { row -> row.fingerprint in handled } }
        scoped.groupBy { it.ownerKey to it.timetableId }.forEach { (key, group) ->
            val (owner, table) = key
            check(owner == currentOwner) { "账号已改变，请重新刷新课表" }
            val state = requireNotNull(state(owner, table))
            val local = if (kept.isNotEmpty() || state.retained == null && ignored.isNotEmpty()) {
                val start = requireNotNull(db.timetableDao().getTimetableByIdSync(table)).startTime.time
                db.eventItemDao().versionClasses(table).filter { it.isTeachingCourse() }
                    .groupBy({ it.subjectId }, { it.toMergeLesson(start) })
            } else emptyMap()
            val retained = SourceTimetableDiff.restoreRetained(state, owner, table, group.first().termId, local, ignored)
            // 确认时再读一次实际课次。已经编辑或删除的本地课不能记成之前的教务原值。
            val matched = group.flatMap { update ->
                val lessons = local[update.subjectId].orEmpty()
                update.rows.filter { row ->
                    row.fingerprint in kept && row.beforeLesson != null && row.afterLesson != null &&
                        lessons.count { it == row.beforeLesson } == 1 && row.afterLesson !in lessons
                }.map { it.fingerprint }
            }.toSet()
            save(owner, table, SourceTimetableDiff.resolve(state.copy(retained = retained), group, handled, matched))
        }
    }
}
