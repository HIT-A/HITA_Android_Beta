package cn.limpu.hita.data.repository

import cn.limpu.hita.data.model.GitHubRelease
import com.google.gson.Gson
import com.limpu.hitauser.data.model.CheckUpdateResult
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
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
    private const val MANIFEST = "https://raw.githubusercontent.com/$BETA_REPO/main/update.json"
    private const val MAX_NOTES_RESPONSE = 256 * 1024L
    private val client = OkHttpClient.Builder()
        .callTimeout(5, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    private inline fun <T> get(url: String, consume: (ResponseBody) -> T): T {
        val request = Request.Builder().url(url).header("Cache-Control", "no-cache, no-store").build()
        return client.newCall(request).execute().use { response ->
            check(response.code == 200)
            consume(checkNotNull(response.body))
        }
    }

    fun current(): BetaRelease? = get(MANIFEST) { BetaManifest.read(it.byteStream()) }

    fun check(consent: String, stillJoined: () -> Boolean): BetaUpdate? {
        if (!stillJoined()) return null
        val release = current() ?: return null
        if (!stillJoined()) return null
        val tagUrl = "https://api.github.com/repos/$BETA_REPO/releases/tags/v${release.versionName}"
        val metadata = get(tagUrl) {
            require(!it.source().request(MAX_NOTES_RESPONSE + 1))
            Gson().fromJson(it.charStream(), GitHubRelease::class.java)
        }
        return fromMetadata(release, metadata, consent)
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
