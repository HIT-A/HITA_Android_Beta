package cn.limpu.hita.update

import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.ApkTarget
import cn.limpu.hita.data.repository.BetaFeed
import cn.limpu.hita.data.repository.BetaFeedException
import cn.limpu.hita.data.repository.BetaProblem
import cn.limpu.hita.data.repository.BetaRelease
import cn.limpu.hita.data.repository.BetaSubscription
import cn.limpu.hita.data.repository.BetaUpdate
import cn.limpu.hita.utils.FileProviderUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

internal fun betaFailureMessage(reason: String?): Int = when (reason) {
    BetaProblem.NETWORK.name -> R.string.beta_network_failed
    BetaProblem.TLS.name -> R.string.beta_tls_failed
    BetaProblem.RATE_LIMIT.name -> R.string.beta_rate_limited
    BetaProblem.SERVICE.name -> R.string.beta_service_failed
    BetaProblem.INVALID.name -> R.string.beta_info_invalid
    else -> R.string.check_for_update_failed
}

/**
 * 公测可随时停发。仅在当前页面前台交给安装器，不在公共下载目录或通知栏留下绕过复核的入口。
 * 授权页往返由 InstallPermissionGate 处理，返回后从第一次复核开始。
 */
internal object BetaInstaller {
    fun start(activity: AppCompatActivity, update: BetaUpdate, finished: () -> Unit) {
        val app = activity.applicationContext
        val dir = File(app.cacheDir, "beta-updates")
        val file = File(dir, "${UUID.randomUUID()}.apk")
        val release = update.release
        val download = ApkDownload()
        val checks = Dispatcher()
        val manifests = BetaFeed.installerSource(checks)
        val target = ApkTarget.beta(release)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.update_download_progress_title, release.versionName))
            .setMessage(activity.getString(R.string.beta_checking))
            .setNegativeButton(R.string.cancel, null)
            .create()

        val task = activity.lifecycleScope.launch {
            var failure = R.string.beta_unavailable
            var launched = false
            val joined = { BetaSubscription.current(app) == update.consent }
            val stillActive = {
                coroutineContext.ensureActive()
                joined()
            }
            val stop = object : DefaultLifecycleObserver {
                override fun onStop(owner: LifecycleOwner) {
                    this@launch.cancel()
                    download.cancel()
                    checks.cancelAll()
                }
            }
            try {
                activity.lifecycle.addObserver(stop)
                dialog.show()
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { dialog.cancel() }
                dialog.setOnCancelListener {
                    this@launch.cancel()
                    download.cancel()
                    checks.cancelAll()
                }

                withContext(Dispatchers.IO) {
                    failure = R.string.beta_download_failed
                    check(dir.isDirectory || dir.mkdirs())
                    // 安装器异步读取成功交接的文件，下次下载才清理过期副本。
                    val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
                    dir.listFiles()?.filter { it.extension == "apk" && it.lastModified() < cutoff }
                        ?.forEach { it.delete() }
                    download.save(target, file, checkpoint = { check(joined()) }, beforeAttempt = {
                        failure = R.string.beta_unavailable
                        check(recommended(release, stillActive) { manifests.current(stillActive) })
                        failure = R.string.beta_download_failed
                    }) { mirror, percent ->
                        val label = if (mirror) R.string.apk_download_mirror else R.string.apk_download_github
                        withContext(Dispatchers.Main) {
                            dialog.setMessage(activity.getString(label, percent))
                        }
                    }
                    failure = R.string.beta_verify_failed
                    withContext(Dispatchers.Main) { dialog.setMessage(activity.getString(R.string.beta_verifying)) }
                    check(UpdateApkVerifier.verifyIdentity(app, file, target))
                    ensureActive()
                    failure = R.string.beta_unavailable
                    check(recommended(release, stillActive) { manifests.confirm(stillActive) })
                }
                ensureActive()
                check(joined())
                failure = R.string.beta_install_failed
                check(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                check(ApkInstallLauncher.canInstallPackages(activity))
                val intent = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(FileProviderUtils.getUriForFile(app, file), "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                launched = ApkInstallLauncher.launchInstall(activity, intent)
                check(launched)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                val message = when (e) {
                    is ApkDownload.Mismatch -> R.string.beta_verify_failed
                    is BetaFeedException -> betaFailureMessage(e.problem.name)
                    else -> failure
                }
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            } finally {
                activity.lifecycle.removeObserver(stop)
                if (!launched) file.delete()
                if (dialog.isShowing && !activity.isDestroyed) dialog.dismiss()
            }
        }
        task.invokeOnCompletion { finished() }
    }

    internal fun recommended(
        expected: BetaRelease, joined: () -> Boolean, current: () -> BetaRelease?,
    ) = joined() && current() == expected && joined()
}
