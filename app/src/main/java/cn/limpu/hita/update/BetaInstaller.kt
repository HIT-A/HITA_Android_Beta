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
import cn.limpu.hita.data.repository.BetaFeed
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
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 公测可随时停发。仅在当前页面前台交给安装器，不在公共下载目录或通知栏留下绕过复核的入口。
 * 授权页往返由 InstallPermissionGate 处理，返回后从第一次复核开始。
 */
internal object BetaInstaller {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .callTimeout(5, TimeUnit.MINUTES)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun start(activity: AppCompatActivity, update: BetaUpdate, finished: () -> Unit) {
        val app = activity.applicationContext
        val dir = File(app.cacheDir, "beta-updates")
        val file = File(dir, "${UUID.randomUUID()}.apk")
        val release = update.release
        val download = Download()
        val dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.update_download_progress_title, release.versionName))
            .setMessage(activity.getString(R.string.beta_checking))
            .setNegativeButton(R.string.cancel, null)
            .create()

        val task = activity.lifecycleScope.launch {
            var failure = R.string.beta_unavailable
            var launched = false
            val joined = { BetaSubscription.current(app) == update.consent }
            val stop = object : DefaultLifecycleObserver {
                override fun onStop(owner: LifecycleOwner) {
                    this@launch.cancel()
                    download.cancel()
                }
            }
            try {
                activity.lifecycle.addObserver(stop)
                dialog.show()
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { dialog.cancel() }
                dialog.setOnCancelListener {
                    this@launch.cancel()
                    download.cancel()
                }

                withContext(Dispatchers.IO) {
                    check(recommended(release, joined, BetaFeed::current))
                    failure = R.string.beta_download_failed
                    check(dir.isDirectory || dir.mkdirs())
                    // 安装器异步读取成功交接的文件，下次下载才清理过期副本。
                    val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
                    dir.listFiles()?.filter { it.extension == "apk" && it.lastModified() < cutoff }
                        ?.forEach { it.delete() }
                    download.save(release, file, { ensureActive(); check(joined()) }) { percent ->
                        withContext(Dispatchers.Main) {
                            dialog.setMessage(activity.getString(R.string.update_download_progress_percent, percent))
                        }
                    }
                    failure = R.string.beta_verify_failed
                    withContext(Dispatchers.Main) { dialog.setMessage(activity.getString(R.string.beta_verifying)) }
                    check(BetaApkVerifier.verify(app, file, release))
                    ensureActive()
                    failure = R.string.beta_unavailable
                    check(recommended(release, joined, BetaFeed::current))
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
            } catch (_: Exception) {
                ensureActive()
                Toast.makeText(app, failure, Toast.LENGTH_LONG).show()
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

    internal fun allowed(url: HttpUrl) =
        url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            url.host in setOf("github.com", "release-assets.githubusercontent.com",
                "objects.githubusercontent.com", "github-releases.githubusercontent.com")

    private class Download {
        @Volatile private var active: Call? = null
        fun cancel() = active?.cancel()

        suspend fun save(
            release: BetaRelease,
            file: File,
            checkActive: () -> Unit,
            progress: suspend (Int) -> Unit,
        ) {
            var request = Request.Builder().url(release.downloadUrl).build()
            repeat(5) {
                check(allowed(request.url))
                val call = client.newCall(request)
                active = call
                checkActive()
                call.execute().use { response ->
                    if (response.isRedirect) {
                        val next = checkNotNull(request.url.resolve(checkNotNull(response.header("Location"))))
                        request = Request.Builder().url(next).build()
                        return@repeat
                    }
                    check(response.code == 200)
                    val body = checkNotNull(response.body)
                    check(body.contentLength() == -1L || body.contentLength() == release.sizeBytes)
                    val input = body.byteStream()
                    file.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        var shown = -1
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            checkActive()
                            total += count
                            check(total <= release.sizeBytes)
                            output.write(buffer, 0, count)
                            val percent = (100 * total / release.sizeBytes).toInt()
                            if (percent != shown) {
                                shown = percent
                                progress(percent)
                            }
                        }
                        check(total == release.sizeBytes)
                    }
                    return
                }
            }
            error("Too many redirects")
        }
    }
}
