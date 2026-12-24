package cn.limpu.hita.data.repository

import cn.limpu.hita.data.model.GitHubRelease
import cn.limpu.hita.data.repository.UpdateRepository.ParsedVersion
import com.limpu.component.data.DataState
import com.limpu.hitauser.data.model.CheckUpdateResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** 只合并同一订阅下正在进行的请求。完成即丢弃，不把上次推荐当成本次结果。 */
internal class SharedRequest<K, V>(
    private val scope: CoroutineScope,
    private val fetch: suspend (K) -> V,
) {
    private val active = mutableMapOf<K, Deferred<V>>()

    suspend fun await(key: K): V {
        val request = synchronized(active) {
            active[key]?.takeIf { it.isActive } ?: scope.async { fetch(key) }.also { task ->
                active[key] = task
                task.invokeOnCompletion {
                    synchronized(active) { if (active[key] === task) active.remove(key) }
                }
            }
        }
        return request.await()
    }
}

internal object UpdatePolicy {
    private const val STABLE_URL = "https://github.com/HIT-A/HITA_Android/releases"

    fun stableVersion(release: GitHubRelease): ParsedVersion? {
        if (release.draft != false || release.prerelease != false) return null
        return ParsedVersion.parse(release.tagName)?.takeIf { it.preLabel == null }
    }

    private fun stableResult(releases: List<GitHubRelease>, current: ParsedVersion): CheckUpdateResult {
        val (version, release) = releases.filterNotNull().mapNotNull { release ->
            stableVersion(release)?.let { it to release }
        }.maxByOrNull { it.first } ?: error("No stable release")
        val name = version.displayName()
        val apk = release.assets.orEmpty().filterNotNull().singleOrNull {
            it.name in setOf("HITA_v$name.apk", "HITAv$name.apk") &&
                it.downloadUrl == "$STABLE_URL/download/${release.tagName}/${it.name}"
        }
        val target = apk?.let { ApkTarget.fromAsset(name, it) }
        return (target?.let(::StableUpdate) ?: CheckUpdateResult()).apply {
            latestVersionName = name
            // 保留旧版跳过/暂缓提示的键。它不是 APK 内部真实的 versionCode。
            latestVersionCode = version.toVersionCode()
            latestUrl = "$STABLE_URL/tag/${release.tagName}"
            downloadUrl = apk?.downloadUrl ?: latestUrl
            downloadCount = apk?.downloadCount ?: 0
            updateLog = release.body.orEmpty().trim()
            shouldUpdate = version > current
        }
    }

    suspend fun check(
        versionName: String,
        versionCode: Long,
        consent: String?,
        currentConsent: () -> String?,
        stable: suspend () -> List<GitHubRelease>,
        beta: (String, () -> Boolean) -> BetaUpdate?,
    ): DataState<CheckUpdateResult> = coroutineScope {
        val current = ParsedVersion.parse(versionName)
            ?: return@coroutineScope DataState(DataState.STATE.FETCH_FAILED)
        val joined = { consent != null && consent == currentConsent() }
        val official = async { attempt { stableResult(stable(), current) } }
        val trial = if (consent != null && joined()) {
            attempt { beta(consent, joined) }
        } else Result.success(null)

        val stableResult = official.await().getOrNull()
        val offer = trial.getOrNull()
        val target = ParsedVersion.parse(offer?.release?.versionName)
        val stableVersion = ParsedVersion.parse(stableResult?.latestVersionName)
        when {
            offer != null && target != null && target > current &&
                offer.release.versionCode > versionCode && offer.consent == consent && joined() &&
                (stableVersion == null || target > stableVersion) -> DataState<CheckUpdateResult>(offer)
            stableResult?.shouldUpdate == true -> DataState(stableResult)
            trial.isFailure && joined() -> DataState(
                DataState.STATE.FETCH_FAILED,
                (trial.exceptionOrNull() as? BetaFeedException)?.problem?.name,
            )
            stableResult == null -> DataState(DataState.STATE.FETCH_FAILED)
            else -> DataState(stableResult)
        }
    }

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
