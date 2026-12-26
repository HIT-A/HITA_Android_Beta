package cn.limpu.hita.ui.main.timetable

import cn.limpu.hita.data.repository.*
import org.junit.Assert.*
import org.junit.Test

class TimetableChangeReviewTest {
    private fun room(week: Int, day: Int = 1): PendingChangeRow {
        val start = (7L * week + day) * 86_400_000
        val before = MergeLesson("Math", "A", "Lee", start, start + 3_600_000, 1, 2, week)
        return PendingChangeRow("$week-$day", "math", "Math", PendingChangeKind.LESSON_DETAILS,
            "0", 0, 1, 2, "", "", before, before.copy(place = "B"))
    }

    private fun course(vararg rows: PendingChangeRow): PendingCourseUpdate {
        val local = MergeCourse("id", "Math", "math", rows.mapNotNull { it.beforeLesson })
        return PendingCourseUpdate("term", "table", "math", "id", "Math", false, local,
            local.copy(lessons = rows.mapNotNull { it.afterLesson }), rows.toList(), "owner")
    }

    @Test fun twoWeekdaysAreGroupedIndependentlyAndKeepAllFingerprints() {
        val batch = course(room(10), room(9), room(9, 3), room(10, 3))
        val review = TimetableChangeReview(listOf(batch), mutableMapOf())
        val groups = review.courses.single().groups
        assertEquals(listOf(listOf("9-1", "10-1"), listOf("9-3", "10-3")),
            groups.map { g -> g.map { it.fingerprint } })
        assertTrue(review.selected(true).isEmpty() && review.selected(false).isEmpty())
        review.choose(groups.first(), true)
        review.choose(groups.last(), false)
        review.choose(listOf(room(10, 3)), null)
        assertEquals(setOf("9-1", "10-1"), review.selected(true))
        assertEquals(setOf("9-3"), review.selected(false))
        review.clear()
        assertTrue(review.rows.all { review.selection(it) == null })
    }

    @Test fun missingWeeksGapsAndDifferentSchedulesAreNeverCollapsed() {
        val second = room(2)
        val changed = requireNotNull(second.afterLesson)
        val rows = listOf(room(3), room(2, 2), second.copy(afterLesson = changed.copy(place = "C")),
            second.copy(afterLesson = changed.copy(teacher = "Wu")),
            second.copy(afterLesson = changed.copy(fromMillis = changed.fromMillis + 60_000)),
            second.copy(afterLesson = changed.copy(lastNumber = 3)),
            second.copy(kind = PendingChangeKind.LESSON_ADDED, beforeLesson = null),
            second.copy(sourceBeforeLesson = second.beforeLesson))
        for (other in rows) {
            assertEquals(2, TimetableChangeReview(listOf(course(room(1), other)), mutableMapOf())
                .courses.single().groups.size)
        }
        val separate = listOf(course(room(0), room(1)), course(room(2)).copy(timetableId = "other"))
        assertEquals(listOf(2, 1), TimetableChangeReview(separate, mutableMapOf()).courses.map { it.groups.size })
    }

    @Test fun aRefreshedConflictOrClearCannotReviveAnEarlierBulkChoice() {
        val saved = mutableMapOf<Pair<String, Boolean>, Boolean>()
        val initial = course(room(1), room(2))
        val ordinary = TimetableChangeReview(listOf(initial), saved)
        val conflict = TimetableChangeReview(listOf(initial.copy(localChanged = true)), saved)
        ordinary.choose(ordinary.ordinary, true)
        conflict.discardStaleChoices()
        assertTrue(ordinary.selected(true).isEmpty())
        conflict.choose(listOf(room(2)), false)
        ordinary.clear()
        assertTrue(saved.isEmpty())
    }

    @Test fun bulkOperationsRespectPreviousKeepsAndLocalConflictsAcrossRefresh() {
        val saved = mutableMapOf<Pair<String, Boolean>, Boolean>()
        val previous = room(4).copy(sourceAfterLesson = room(4).beforeLesson)
        val regular = course(room(1), room(2), previous)
        val conflict = course(room(5), room(6)).copy(localChanged = true)
        val review = TimetableChangeReview(listOf(regular, conflict), saved)
        assertEquals(2, review.courses.last().groups.size)
        review.choose(listOf(previous), false)
        review.choose(review.ordinary, true)
        assertEquals(setOf("1-1", "2-1"), review.selected(true))
        assertEquals(setOf("4-1"), review.selected(false))
        review.choose(review.ordinary, false)
        assertEquals(setOf("1-1", "2-1", "4-1"), review.selected(false))
        val changed = TimetableChangeReview(listOf(course(room(1)).copy(localChanged = true)), saved)
        assertNull(changed.selection(room(1)))
        assertTrue(changed.selected(false).isEmpty())
    }
}
