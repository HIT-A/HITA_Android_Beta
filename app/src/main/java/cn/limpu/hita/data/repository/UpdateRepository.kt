package cn.limpu.hita.data.repository

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.data.model.GitHubRelease
import cn.limpu.hita.data.model.ReleaseHistoryItem
import cn.limpu.hita.data.source.web.GitHubWebSource
import com.limpu.component.data.DataState
import com.limpu.hitauser.data.model.CheckUpdateResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UpdateRepository @Inject constructor(
    githubWebSource: GitHubWebSource,
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stable = SharedRequest<Unit, List<GitHubRelease>>(scope) { githubWebSource.listReleases() }
    private val checks = SharedRequest<CheckKey, DataState<CheckUpdateResult>>(scope) { key ->
        UpdatePolicy.check(
            BuildConfig.VERSION_NAME, key.code, key.consent,
            currentConsent = { BetaSubscription.current(context) },
            stable = { stable.await(Unit) },
            beta = BetaFeed::check,
        )
    }

    private data class CheckKey(val code: Long, val consent: String?)

    fun checkUpdate(versionCode: Long): LiveData<DataState<CheckUpdateResult>> {
        val key = CheckKey(versionCode, BetaSubscription.current(context))
        val result = MutableLiveData<DataState<CheckUpdateResult>>()
        scope.launch { result.postValue(checks.await(key)) }
        return result
    }

    fun getReleaseHistory(limit: Int = 10): LiveData<DataState<List<ReleaseHistoryItem>>> {
        val result = MutableLiveData<DataState<List<ReleaseHistoryItem>>>()
        scope.launch {
            try {
                val items = stable.await(Unit).asSequence().filterNotNull().mapNotNull { release ->
                    val version = UpdatePolicy.stableVersion(release) ?: return@mapNotNull null
                    ReleaseHistoryItem(
                        versionName = version.displayName(),
                        releaseName = release.name ?: release.tagName ?: version.displayName(),
                        markdown = release.body.orEmpty().trim().ifBlank { "暂无更新说明" },
                        htmlUrl = release.htmlUrl.orEmpty(),
                        prerelease = false,
                    )
                }.take(limit).toList()
                result.postValue(DataState(items))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                result.postValue(DataState(DataState.STATE.FETCH_FAILED))
            }
        }
        return result
    }

    internal data class ParsedVersion(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val preLabel: String?,
        val preNum: Int?
    ) : Comparable<ParsedVersion> {
        private fun preLabelRank(label: String): Int {
            return when (label.lowercase(Locale.ROOT)) {
                "alpha", "a" -> 1
                "beta", "b" -> 2
                "rc" -> 3
                else -> 4
            }
        }

        override fun compareTo(other: ParsedVersion): Int {
            if (major != other.major) return major.compareTo(other.major)
            if (minor != other.minor) return minor.compareTo(other.minor)
            if (patch != other.patch) return patch.compareTo(other.patch)

            val thisPre = preLabel
            val otherPre = other.preLabel
            if (thisPre == null && otherPre == null) return 0
            if (thisPre == null) return 1
            if (otherPre == null) return -1

            val labelCmp = preLabelRank(thisPre).compareTo(preLabelRank(otherPre))
            if (labelCmp != 0) return labelCmp
            val nameCmp = thisPre.compareTo(otherPre)
            if (nameCmp != 0) return nameCmp

            val a = preNum ?: 0
            val b = other.preNum ?: 0
            return a.compareTo(b)
        }

        fun displayName(): String {
            val base = "$major.$minor.$patch"
            return if (preLabel == null) {
                base
            } else {
                if (preNum != null) "$base-$preLabel.$preNum" else "$base-$preLabel"
            }
        }

        fun toVersionCode(): Long {
            val base = major * 1_000_000L + minor * 1_000L + patch
            val suffix = if (preLabel == null) {
                999
            } else {
                val rank = preLabelRank(preLabel)
                val num = preNum?.coerceIn(0, 99) ?: 0
                rank * 100 + num
            }
            return base * 1000 + suffix
        }

        companion object {
            private const val NUMBER = "(?:0|[1-9][0-9]{0,8})"
            private val version = Regex(
                """v?($NUMBER)\.($NUMBER)(?:\.($NUMBER))?(?:-(?:release|final|ga|stable|(alpha|a|beta|b|rc)(?:[.-]?($NUMBER))?))?"""
            )

            /** 完整匹配，不能从未知后缀或标题中截出一个正式版本号。 */
            fun parse(input: String?): ParsedVersion? {
                val tag = when (val text = input?.lowercase(Locale.ROOT) ?: return null) {
                    "v3.0.3release" -> "3.0.3"
                    "v2.5.0new" -> "2.5.0"
                    "v2.5.6-upstream.1" -> "2.5.6"
                    else -> text
                }
                val match = version.matchEntire(tag) ?: return null
                val label = when (val value = match.groups[4]?.value) {
                    "a" -> "alpha"
                    "b" -> "beta"
                    else -> value
                }
                return ParsedVersion(
                    match.groupValues[1].toInt(), match.groupValues[2].toInt(),
                    match.groups[3]?.value?.toInt() ?: 0, label, match.groups[5]?.value?.toInt()
                )
            }
        }
    }
}
