package cn.limpu.hita.data.repository

import android.util.Log
import cn.limpu.hita.data.model.GitHubRelease
import com.google.gson.Gson
import com.limpu.hitauser.data.model.CheckUpdateResult
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** 下载只使用不可变的清单，不信任展示层可变的 downloadUrl。 */
internal class BetaUpdate(val release: BetaRelease, val consent: String) : CheckUpdateResult() {
    init {
        latestVersionName = release.versionName
        latestVersionCode = release.versionCode
        latestUrl = "https://github.com/$BETA_REPO/releases/tag/v$latestVersionName"
        downloadUrl = release.downloadUrl
        shouldUpdate = true
    }
}

/** 公测只读取清单指定的那条预发布。独立客户端无账号、Cookie 或磁盘缓存。 */
internal object BetaFeed {
    private const val MAX_NOTES_RESPONSE = 256 * 1024
    private val client = OkHttpClient.Builder()
        .callTimeout(5, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val manifests = BetaManifestSource(client, ::report)

    // 只记录固定阶段、分类、状态码和异常类型，绝不输出请求、正文或订阅标识。
    private fun report(stage: String, failure: BetaFeedException) {
        Log.println(Log.WARN, "HitaUpdate", "stage=$stage reason=${failure.problem} " +
            "http=${failure.status ?: "-"} type=${failure.cause?.javaClass?.simpleName ?: "-"}")
    }

    /** 下载使用独立调度器，关闭弹窗时只取消本次安装的复核请求。 */
    fun installerSource(dispatcher: Dispatcher): BetaManifestSource =
        BetaManifestSource(client.newBuilder().dispatcher(dispatcher).build(), ::report)

    fun check(consent: String, stillJoined: () -> Boolean): BetaUpdate? {
        val release = manifests.current(stillJoined) ?: return null
        if (!stillJoined()) return null
        val request = Request.Builder()
            .url("https://api.github.com/repos/$BETA_REPO/releases/tags/v${release.versionName}")
            .header("Cache-Control", "no-cache, no-store")
            .build()
        return try {
            readBetaJson(client, request, MAX_NOTES_RESPONSE) { bytes ->
                val metadata = Gson().fromJson(bytes.toString(Charsets.UTF_8), GitHubRelease::class.java)
                fromMetadata(release, metadata, consent)
            }
        } catch (e: BetaFeedException) {
            report("release", e)
            throw e
        }
    }

    internal fun fromMetadata(release: BetaRelease, metadata: GitHubRelease, consent: String): BetaUpdate {
        require(metadata.tagName == "v${release.versionName}" && metadata.publishedAt == release.publishedAt)
        require(metadata.prerelease == true && metadata.draft == false)
        val asset = metadata.assets.orEmpty().single { it.name == release.fileName }
        require(asset.state == "uploaded" && asset.downloadUrl == release.downloadUrl && asset.size == release.sizeBytes)
        require(asset.digest == null || asset.digest == "sha256:${release.sha256}")
        return BetaUpdate(release, consent).apply {
            updateLog = metadata.body.orEmpty().trim()
            downloadCount = asset.downloadCount
        }
    }
}
