package cn.limpu.hita.update

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import cn.limpu.hita.data.repository.BetaRelease
import cn.limpu.hita.data.repository.HITA_ID
import java.io.File
import java.security.MessageDigest

/** 仅适用于官方单签名公测包。证书轮换需与公测仓 APK 验收规则一起更新。 */
internal object BetaApkVerifier {
    private const val SIGNER = "ddfb69251f16682a407d1c3119c476e7f8885e84a9e76ab1a856e9c93386def5"

    internal data class Identity(
        val id: String,
        val name: String?,
        val code: Long,
        val signer: String?,
        val debuggable: Boolean,
    )

    fun compatible(installed: Identity, apk: Identity, release: BetaRelease): Boolean =
        installed.id == HITA_ID && apk.id == installed.id &&
            apk.code == release.versionCode && apk.code > installed.code &&
            apk.name == release.versionName && !installed.debuggable && !apk.debuggable &&
            installed.signer == SIGNER && apk.signer == installed.signer

    fun hasExpectedBytes(file: File, release: BetaRelease): Boolean {
        if (file.length() != release.sizeBytes) return false
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                hash.update(buffer, 0, read)
            }
        }
        return hash.digest().hex() == release.sha256
    }

    @Suppress("DEPRECATION")
    fun verify(context: Context, file: File, release: BetaRelease): Boolean {
        if (!hasExpectedBytes(file, release)) return false
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val installed = pm.getPackageInfo(context.packageName, flags)
        val apk = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: return false
        return compatible(installed.identity(), apk.identity(), release)
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.identity(): Identity {
        val signers = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        val digest = signers?.singleOrNull()?.let {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex()
        }
        return Identity(
            packageName, versionName, PackageInfoCompat.getLongVersionCode(this), digest,
            applicationInfo?.flags?.and(ApplicationInfo.FLAG_DEBUGGABLE) != 0,
        )
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}
