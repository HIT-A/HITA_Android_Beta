package cn.limpu.hita.data.repository

import cn.limpu.hita.data.model.GitHubAsset
import cn.limpu.hita.data.model.GitHubRelease
import com.limpu.component.data.DataState
import com.limpu.hitauser.data.model.CheckUpdateResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    private fun stable(tag: String = "v3.3.5") =
        GitHubRelease(tagName = tag, draft = false, prerelease = false)

    private fun check(
        version: String = CURRENT,
        code: Long = CURRENT_CODE,
        consent: String? = "active",
        joined: () -> String? = { consent },
        official: () -> List<GitHubRelease> = { listOf(stable()) },
        beta: (String, () -> Boolean) -> BetaUpdate? = { token, _ -> BetaUpdate(release(), token) },
    ): DataState<CheckUpdateResult> = runBlocking {
        UpdatePolicy.check(version, code, consent, joined, official, beta)
    }

    @Test fun noBetaLookupWithoutExplicitConsentOrInDiagnosticBuild() {
        assertFalse(BetaSubscription.supported)
        var calls = 0
        val check = check(consent = null) { _, _ -> calls++; null }
        assertEquals(0, calls)
        assertEquals(false, check.data?.shouldUpdate)
        assertEquals("3.3.5", check.data?.latestVersionName)
    }

    @Test fun stableFeedRejectsPrereleasesEvenIfGithubFlagIsWrong() {
        listOf(
            stable("v3.3.7-beta.2"), stable("3.3.6-rc.1"), stable("v3.3.6beta.2"),
            stable("v3.3.6-release-beta.1"), stable("HITA v3.4.0"), stable("v3.9.9-test"),
            stable("v3.4.0").copy(prerelease = true), stable().copy(prerelease = null),
            stable().copy(draft = true), stable().copy(draft = null), stable().copy(tagName = null, name = "3.3.7"),
        ).forEach { assertNull(UpdatePolicy.stableVersion(it)) }
        assertNotNull(UpdatePolicy.stableVersion(stable("v3.2.0-release")))
    }

    @Test fun betaRequiresNewerNameAndRealBuildCode() {
        assertEquals(NEXT_CODE, check().data?.latestVersionCode)
        assertEquals(false, check(code = NEXT_CODE).data?.shouldUpdate)
        assertEquals(false, check(version = NEXT).data?.shouldUpdate)
        assertEquals(false, check(version = "3.3.6").data?.shouldUpdate)
        assertEquals(false, check(version = "3.3.6-rc.1").data?.shouldUpdate)
        assertEquals("3.3.6-beta.10", check(version = "3.3.6-beta.9") { token, _ ->
            BetaUpdate(release("3.3.6-beta.10"), token)
        }.data?.latestVersionName)
    }

    @Test fun sameCoreStableWinsAndOptingOutStillReceivesIt() {
        for (consent in listOf("active", null)) {
            val result = check(consent = consent, official = { listOf(stable("v3.3.6-final")) }).data!!
            assertTrue(result.shouldUpdate)
            assertEquals("3.3.6", result.latestVersionName)
            assertFalse(result is BetaUpdate)
        }
        assertEquals(NEXT, check(version = "3.3.4").data?.latestVersionName)
    }

    @Test fun betaFailureReportsOnlyItsCategoryAndNeverHidesANewerStableRelease() {
        for (problem in BetaProblem.values()) {
            val failure = BetaFeedException(problem, cause = Exception("private detail"))
            val failed = check { _, _ -> throw failure }
            assertEquals(DataState.STATE.FETCH_FAILED, failed.state)
            assertEquals(problem.name, failed.message)
            val available = check(official = { listOf(stable("v3.3.6")) }) { _, _ -> throw failure }
            assertEquals("3.3.6", available.data?.latestVersionName)
            assertNull(available.message)
        }
    }

    @Test fun disabledOrUnavailableChannelDoesNotSuppressOtherSource() {
        val official = { listOf(stable("v3.3.6")) }
        assertEquals("3.3.6", check(official = official) { _, _ -> error("offline") }.data?.latestVersionName)
        assertEquals("3.3.6", check(official = official) { _, _ -> null }.data?.latestVersionName)
        assertEquals(NEXT, check(official = { error("offline") }).data?.latestVersionName)
        assertEquals(DataState.STATE.FETCH_FAILED, check { _, _ -> error("unavailable") }.state)
        assertEquals(DataState.STATE.FETCH_FAILED, check(official = { emptyList() }) { _, _ -> null }.state)
    }

    @Test fun ignoringStaleResultAfterLeavingAndRejoining() {
        var consent: String? = "active"
        val result = check(joined = { consent }) { token, _ ->
            consent = "new"
            BetaUpdate(release(), token)
        }
        assertEquals(false, result.data?.shouldUpdate)
        consent = null
        var calls = 0
        check(joined = { consent }) { _, _ -> calls++; null }
        assertEquals(0, calls)
    }

    @Test fun stableDownloadRequiresCanonicalApkFromCorrectTag() {
        val root = "https://github.com/HIT-A/HITA_Android/releases"
        val name = "HITA_v3.3.6.apk"
        val good = GitHubAsset("$root/download/v3.3.6/$name", name)
        val bad = listOf(good.copy(name = "diagnostic.apk"), good.copy(downloadUrl = "https://example.org/$name"))
        fun get(assets: List<GitHubAsset>) = check(consent = null, official = {
            listOf(stable("v3.3.6").copy(assets = assets))
        }).data?.downloadUrl
        assertEquals(good.downloadUrl, get(bad + good))
        assertEquals("$root/tag/v3.3.6", get(bad))
        assertEquals("$root/tag/v3.3.6", get(listOf(good, good)))
    }

    @Test fun onlyAnExactStableAssetWithADigestGetsTheMirror() {
        val url = "https://github.com/HIT-A/HITA_Android/releases/download/v3.3.6/HITA_v3.3.6.apk"
        val asset = GitHubAsset(url, "HITA_v3.3.6.apk", 3, "uploaded", "sha256:" + release().sha256)
        fun update(a: GitHubAsset) = check(official = {
            listOf(stable("v3.3.6").copy(assets = listOf(a)))
        }).data
        val result = update(asset) as StableUpdate
        assertEquals(url, result.target.githubUrl)
        assertEquals(url, result.downloadUrl)
        assertFalse(update(asset.copy(digest = null)) is StableUpdate)
        assertFalse(update(asset.copy(downloadUrl = release().downloadUrl)) is StableUpdate)
    }

    @Test fun sharesConcurrentChecksButNeverReplaysCompletedOffers() = runBlocking {
        var calls = 0
        val unblock = CompletableDeferred<Unit>()
        val request = SharedRequest<String, Int>(this) {
            val id = ++calls
            unblock.await()
            id
        }
        val first = async { request.await("joined") }
        val second = async { request.await("joined") }
        val third = async { request.await("other") }
        yield()
        unblock.complete(Unit)
        assertEquals(first.await(), second.await())
        assertTrue(first.await() != third.await())
        request.await("joined")
        assertEquals(3, calls)
    }
}
