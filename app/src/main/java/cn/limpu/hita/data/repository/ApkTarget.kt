package cn.limpu.hita.data.repository

import cn.limpu.hita.data.model.GitHubAsset
import com.limpu.hitauser.data.model.CheckUpdateResult

/** 下载目标来自经过核对的版本信息。镜像只提供字节，不能改变版本或校验值。 */
internal class ApkTarget private constructor(
    val versionName: String,
    val versionCode: Long?,
    val sizeBytes: Long,
    val sha256: String,
    val githubUrl: String,
    channel: String,
) {
    val mirrorUrl = "https://download.hita.haoyanhit.cn/$channel/v$versionName/HITA_v$versionName.apk"

    companion object {
        private val stableName = Regex("""(?:0|[1-9][0-9]{0,8})(?:\.(?:0|[1-9][0-9]{0,8})){2}""")
        private val digest = Regex("[0-9a-f]{64}")

        // BetaManifest 对标签、文件名和仓库做过完整校验，订阅与停发检查仍由 BetaInstaller 执行。
        fun beta(release: BetaRelease) = ApkTarget(
            release.versionName, release.versionCode, release.sizeBytes, release.sha256,
            release.downloadUrl, "beta",
        )

        fun fromAsset(version: String, asset: GitHubAsset): ApkTarget? {
            if (asset.state != "uploaded" || asset.name != "HITA_v$version.apk") return null
            val hash = asset.digest?.takeIf { it.startsWith("sha256:") }?.substring(7) ?: return null
            return stable(version, asset.size ?: return null, hash)?.takeIf { it.githubUrl == asset.downloadUrl }
        }

        // WorkManager 只持久化版本、大小和摘要，恢复任务时不从输入数据读取任意 URL。
        fun stable(version: String, size: Long, sha256: String): ApkTarget? {
            if (!stableName.matches(version) || size !in 1..Int.MAX_VALUE.toLong() || !digest.matches(sha256)) return null
            return ApkTarget(
                version, null, size, sha256,
                "https://github.com/HIT-A/HITA_Android/releases/download/v$version/HITA_v$version.apk", "stable",
            )
        }
    }
}

internal class StableUpdate(val target: ApkTarget) : CheckUpdateResult()
