package cn.limpu.hita.update

import cn.limpu.hita.data.repository.ApkTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 每次下载只尝试一个镜像和一个可信原地址。两次尝试绝不拼接文件。 */
internal class ApkDownload(base: OkHttpClient = shared) {
    private val github = base.newBuilder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(5, TimeUnit.MINUTES).readTimeout(30, TimeUnit.SECONDS).build()
    private val mirror = github.newBuilder().connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).build()

    @Volatile private var active: Call? = null
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        active?.cancel()
    }

    class Mismatch : IOException("APK size or SHA-256 mismatch")

    suspend fun save(
        target: ApkTarget,
        file: File,
        checkpoint: () -> Unit,
        beforeAttempt: (fromMirror: Boolean) -> Unit,
        progress: suspend (fromMirror: Boolean, percent: Int) -> Unit,
    ) {
        val context = currentCoroutineContext()
        fun checkActive() {
            context.ensureActive()
            if (cancelled) throw CancellationException("Download cancelled")
            checkpoint()
        }
        for (fromMirror in listOf(true, false)) {
            checkActive()
            beforeAttempt(fromMirror)
            checkActive()
            var verified = false
            try {
                progress(fromMirror, 0)
                transfer(target, file, fromMirror, ::checkActive) { progress(fromMirror, it) }
                checkActive()
                if (!UpdateApkVerifier.hasExpectedBytes(file, target)) throw Mismatch()
                checkActive()
                verified = true
                return
            } catch (failure: IOException) {
                checkActive()
                if (!fromMirror) throw failure
            } finally {
                active = null
                if (!verified && file.exists() && !file.delete()) {
                    checkActive()
                    throw IOException("Cannot discard incomplete APK")
                }
            }
        }
    }

    private suspend fun transfer(
        target: ApkTarget, file: File, fromMirror: Boolean,
        checkActive: () -> Unit, progress: suspend (Int) -> Unit,
    ) {
        var request = Request.Builder().url(if (fromMirror) target.mirrorUrl else target.githubUrl).build()
        repeat(5) {
            if (!fromMirror && !allowedGithub(request.url)) throw IOException("Unexpected download origin")
            val call = (if (fromMirror) mirror else github).newCall(request)
            active = call
            checkActive()
            call.execute().use { response ->
                if (!fromMirror && response.isRedirect) {
                    val next = response.header("Location")?.let { request.url.resolve(it) }
                        ?: throw IOException("Invalid release redirect")
                    request = Request.Builder().url(next).build()
                    return@repeat
                }
                if (response.code != 200) throw IOException("HTTP ${response.code}")
                val body = response.body ?: throw Mismatch()
                val size = target.sizeBytes
                if (body.contentLength() != -1L && body.contentLength() != size) throw Mismatch()
                val stream = body.byteStream()
                file.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    var shown = 0
                    while (true) {
                        checkActive()
                        val count = stream.read(buffer)
                        if (count == -1) break
                        total += count
                        if (total > size) throw Mismatch()
                        output.write(buffer, 0, count)
                        val percent = (100 * total / size).toInt()
                        if (percent != shown) {
                            shown = percent
                            progress(percent)
                        }
                    }
                    if (total != size) throw Mismatch()
                }
                return
            }
        }
        throw IOException("Too many release redirects")
    }

    companion object {
        private val shared = OkHttpClient()
        fun allowedGithub(url: HttpUrl) =
            url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
                url.host in setOf("github.com", "release-assets.githubusercontent.com",
                    "objects.githubusercontent.com", "github-releases.githubusercontent.com")
    }
}
