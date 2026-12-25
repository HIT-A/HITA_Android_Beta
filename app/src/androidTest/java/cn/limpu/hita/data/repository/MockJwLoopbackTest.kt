package cn.limpu.hita.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.web.eas.EASWebSource
import com.limpu.component.data.DataState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit opt-in only. See README_DEV.md. Never read an account from the app. */
@RunWith(AndroidJUnit4::class)
class MockJwLoopbackTest {
    private fun replay(test: suspend (
        TimetableImportFlowHarness, suspend (String) -> TimetableCheckResult, suspend () -> Unit,
    ) -> Unit) {
        assumeTrue(
            "Requires the standalone MockJW service and mockJw=true (see README_DEV.md)",
            InstrumentationRegistry.getArguments().getString("mockJw") == "true",
        )
        runBlocking {
            TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
                // Do not use even the harness's session cookies on the wire.
                val fake = EASToken().apply {
                    campus = EASToken.Campus.SHENZHEN
                    accessToken = "mock-jw"
                    shenzhenApiRole = "01"
                    allowShenzhenApiRelogin = false
                }
                fun source(case: String): EASWebSource {
                    val host = "http://127.0.0.1:18765/case/$case"
                    return EASWebSource(apiHostOverride = host, webHostOverride = host,
                        examApiHostOverride = host, courseSelectionHostOverride = host)
                }
                var api = source("before")
                val term = requireNotNull(api.getAllTermsOnce(fake).data) {
                    "Check the MockJW service and adb reverse on port 18765 (see README_DEV.md)"
                }.single { it.isCurrent }
                val date = requireNotNull(api.getStartDateOnce(fake, term).data)
                val periods = requireNotNull(api.getScheduleStructureOnce(term, true, fake).data)
                f.fetchTerms = { api.getAllTermsOnce(fake) }
                f.fetchDate = { api.getStartDateOnce(fake, term) }
                f.fetchSchedule = { api.getScheduleStructureOnce(term, true, fake) }
                f.fetchSubjects = { api.getSubjectsOfTermOnce(fake, term) }
                f.fetchCourses = { api.getTimetableOfTermOnce(it, fake) }
                suspend fun replace() {
                    assertEquals(DataState.STATE.SUCCESS,
                        f.importer.importTimetableOfTerm(f.session(), term, date, periods).state)
                }
                replace()
                val table = f.tables().single().id
                assertEquals(7, f.events().size)
                suspend fun refresh(case: String): TimetableCheckResult {
                    api = source(case)
                    val result = CompletableDeferred<TimetableCheckResult>()
                    f.importer.checkCurrentTimetable(TimetableCheck(setOf(table))) { result.complete(it) }
                    return withTimeout(30_000L) { result.await() }
                }
                test(f, ::refresh, ::replace)
            }
        }
    }

    @Test fun replayWithRealParserAndIsolatedDatabase() = replay { f, refresh, _ ->
        fun storedCourses() = f.events().associate { event ->
            event.id to listOf(event.from.time, event.to.time, event.place, event.teacher)
        }
        val original = storedCourses()
        assertEquals(7, original.size)
        for ((case, expected) in listOf(
            "terms403" to TimetableCheckResult.DENIED,
            "week403" to TimetableCheckResult.DENIED,
            "broken" to TimetableCheckResult.FAILED,
            "empty" to TimetableCheckResult.FAILED,
            "unavailable" to TimetableCheckResult.FAILED,
        )) {
            assertEquals(case, expected, refresh(case))
            assertEquals(case, original, storedCourses())
            assertEquals(case, 0, f.changes.currentState().pendingCount)
        }
        assertEquals(TimetableCheckResult.PENDING, refresh("changed"))
        val rows = f.changes.currentState().pendingUpdates.flatMap { it.rows }
        assertEquals(1, rows.count { it.kind == PendingChangeKind.LESSON_MOVED })
        assertEquals(5, rows.count { it.kind == PendingChangeKind.LESSON_DETAILS })
        assertEquals(TimetableCheckResult.PENDING, refresh("changed"))
        val repeated = f.changes.currentState().pendingUpdates.flatMap { it.rows }
        assertEquals(6, rows.map { it.fingerprint }.distinct().size)
        assertEquals(rows.sortedBy { it.fingerprint }, repeated.sortedBy { it.fingerprint })
        assertEquals(original, storedCourses())
        TimetableSourceApplier(f.application, f.preferences, f.changes, TimetableMutationLock(), f.database)
            .applyPendingConfirmations(rows.map { it.fingerprint }.toSet(), emptySet())
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("changed"))
        assertEquals(0, f.changes.currentState().pendingCount)
        val events = f.events()
        assertEquals(7, events.size)
        assertEquals(listOf(7, 9), events.filter { it.place == "A212" }.map { it.fromNumber }.sorted())
        assertEquals(2, events.count { it.place == "T2102" })
        assertEquals(2, events.count { it.place == "T2815" })
        assertEquals(1, events.count { it.teacher == "示例教师丁" })
    }

    @Test fun replaceSingleOwner() = replaceRooms(mixed = false)
    @Test fun replaceWithConflictingHistory() = replaceRooms(mixed = true)

    private fun replaceRooms(mixed: Boolean) = replay { f, refresh, replace ->
        val table = f.tables().single().id
        val owner = f.preferences.teachingOwner.current
        val source = SourceTimetableStore(f.database)
        val other = "mock-legacy-owner"
        assertEquals(TimetableCheckResult.PENDING, refresh("rooms"))
        val before = f.changes.currentState()
        val ids = before.pendingUpdates.flatMap { it.rows }.map { it.fingerprint }.toSet()
        assertEquals(4, ids.size)
        f.changes.markPromptShown(before.promptKeys())
        val initial = requireNotNull(source.state(owner, table))
        if (mixed) {
            source.save(other, table, initial)
            assertEquals(TimetableCheckResult.OWNER_CONFLICT, refresh("rooms"))
            assertEquals(4, f.changes.currentState().pendingCount)
        }
        replace()
        assertEquals(table, f.tables().single().id)
        assertEquals(7, f.events().size)
        assertEquals(2, f.events().count { it.place == "T2102" })
        assertEquals(2, f.events().count { it.place == "T2815" })
        assertEquals(0, f.events().count { it.place == "T5605" })
        assertEquals(0, f.changes.currentState().pendingCount)
        assertTrue(f.changes.currentState().shownPromptKeys.isEmpty())
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("rooms"))
        assertEquals(TimetableCheckResult.PENDING, refresh("changed"))
        val next = f.changes.currentState().pendingUpdates.flatMap { it.rows }
        assertEquals(2, next.size)
        assertEquals(1, next.count { it.kind == PendingChangeKind.LESSON_MOVED })
        assertEquals(1, next.count { it.kind == PendingChangeKind.LESSON_DETAILS })
        assertTrue(next.none { it.fingerprint in ids })
        val applier = TimetableSourceApplier(f.application, f.preferences, f.changes, TimetableMutationLock(), f.database)
        applier.applyPendingConfirmations(next.map { it.fingerprint }.toSet(), emptySet())
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("changed"))
        assertEquals(listOf(7, 9), f.events().filter { it.place == "A212" }.map { it.fromNumber }.sorted())
        if (mixed) assertEquals(initial, source.state(other, table))
    }
}
