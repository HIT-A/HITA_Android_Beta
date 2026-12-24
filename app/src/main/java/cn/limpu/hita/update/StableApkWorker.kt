package cn.limpu.hita.update

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.ApkTarget
import cn.limpu.hita.utils.FileProviderUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/** 仅用于带 GitHub SHA-256 的正式包。公测安装必须在前台复核推荐，绝不入队。 */
class StableApkWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val target = ApkTarget.stable(
            inputData.getString(VERSION) ?: return Result.failure(),
            inputData.getLong(SIZE, 0), inputData.getString(HASH) ?: return Result.failure(),
        ) ?: return Result.failure()
        val download = ApkDownload()
        // 收到停止信号时立刻取消阻塞中的网络请求。
        return coroutineScope {
            val task = async(Dispatchers.IO) { install(target, download) }
            try {
                task.await()
            } finally {
                download.cancel()
            }
        }
    }

    private suspend fun install(target: ApkTarget, download: ApkDownload): Result {
        val app = applicationContext
        val dir = File(app.cacheDir, "stable-updates")
        val file = File(dir, "$id.apk")
        var handedOff = false
        try {
            check(dir.isDirectory || dir.mkdirs())
            val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
            dir.listFiles()?.filter { it.extension == "apk" && it.lastModified() < cutoff }?.forEach { it.delete() }
            download.save(target, file, checkpoint = {}, beforeAttempt = {}) { mirror, percent ->
                if (percent % 5 == 0) setProgress(workDataOf(MIRROR to mirror, PERCENT to percent))
            }
            if (!UpdateApkVerifier.verifyIdentity(app, file, target)) throw ApkDownload.Mismatch()
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(FileProviderUtils.getUriForFile(app, file), ApkInstallLauncher.APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            withContext(Dispatchers.Main) {
                ensureActive()
                if (isStopped) throw CancellationException()
                if (!ApkInstallLauncher.canInstallPackages(app)) {
                    ApkInstallLauncher.postUnknownSourceNotification(app)
                } else {
                    if (!ApkInstallLauncher.isAppInForeground() || !ApkInstallLauncher.launchInstall(app, intent)) {
                        ApkInstallLauncher.postInstallReadyNotification(app, target.versionName, intent)
                    }
                    handedOff = true
                }
            }
            return if (handedOff) Result.success() else Result.failure(workDataOf(PERMISSION to true))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return Result.failure(workDataOf(MISMATCH to (error is ApkDownload.Mismatch)))
        } finally {
            if (!handedOff) file.delete()
        }
    }

    companion object {
        private const val VERSION = "version"
        private const val SIZE = "size"
        private const val HASH = "sha256"
        private const val PERCENT = "percent"
        private const val MIRROR = "mirror"
        private const val MISMATCH = "mismatch"
        private const val PERMISSION = "permission"

        internal fun start(activity: AppCompatActivity, target: ApkTarget, retry: () -> Unit, finished: () -> Unit) {
            val job = activity.lifecycleScope.launch {
                val work = WorkManager.getInstance(activity)
                val request = OneTimeWorkRequestBuilder<StableApkWorker>().setInputData(
                    workDataOf(VERSION to target.versionName, SIZE to target.sizeBytes, HASH to target.sha256)
                ).build()
                val dialog = AlertDialog.Builder(activity)
                    .setTitle(activity.getString(R.string.update_download_progress_title, target.versionName))
                    .setMessage(R.string.update_download_progress_waiting)
                    .setCancelable(false)
                    .setNegativeButton(R.string.button_cancel) { _, _ -> work.cancelWorkById(request.id) }
                    .create()
                try {
                    dialog.show()
                    work.enqueueUniqueWork("hita-stable-apk", ExistingWorkPolicy.REPLACE, request)
                    val info = work.getWorkInfoByIdFlow(request.id).filterNotNull().first { current ->
                        val percent = current.progress.getInt(PERCENT, -1)
                        if (percent == 100) dialog.setMessage(activity.getString(R.string.beta_verifying))
                        else if (percent >= 0) {
                            val label = if (current.progress.getBoolean(MIRROR, true)) {
                                R.string.apk_download_mirror
                            } else R.string.apk_download_github
                            dialog.setMessage(activity.getString(label, percent))
                        }
                        current.state.isFinished
                    }
                    if (info.state == WorkInfo.State.FAILED && !activity.isFinishing && !activity.isDestroyed) {
                        val message = when {
                            info.outputData.getBoolean(MISMATCH, false) -> R.string.apk_check_failed
                            info.outputData.getBoolean(PERMISSION, false) -> R.string.install_unknown_source_required
                            else -> R.string.apk_download_failed
                        }
                        AlertDialog.Builder(activity)
                            .setTitle(R.string.update_failed_title)
                            .setMessage(message)
                            .setPositiveButton(R.string.update_failed_retry) { _, _ -> retry() }
                            .setNegativeButton(R.string.button_cancel, null)
                            .show()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Toast.makeText(activity, R.string.download_failed, Toast.LENGTH_LONG).show()
                } finally {
                    if (dialog.isShowing && !activity.isDestroyed) dialog.dismiss()
                }
            }
            job.invokeOnCompletion { finished() }
        }
    }
}
