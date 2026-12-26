package cn.limpu.hita.update

import cn.limpu.hita.data.model.GitHubAsset
import cn.limpu.hita.data.repository.ApkTarget
import cn.limpu.hita.data.repository.CURRENT_CODE
import cn.limpu.hita.data.repository.NEXT
import cn.limpu.hita.data.repository.release
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException

class ApkDownloadTest {
    @get:Rule val temp = TemporaryFolder()
    private val beta = ApkTarget.beta(release())
    private val stable = checkNotNull(ApkTarget.stable("3.3.6", 3, beta.sha256))
    private val calls = mutableListOf<String>()
    private val file get() = File(temp.root, "update.apk")

    private fun Request.reply(text: String = "abc", code: Int = 200, redirect: String? = null) =
        Response.Builder().request(this).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .apply { if (redirect != null) header("Location", redirect) }.body(text.toResponseBody()).build()

    // 经过真实 OkHttp 请求/响应处理，拦截在网络之前，不访问生产服务。
    private fun download(answer: Request.() -> Response) = ApkDownload(
        OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            calls += req.url.toString()
            req.answer()
        }.build()
    )

    private fun ApkDownload.run(
        target: ApkTarget = beta,
        checkpoint: () -> Unit = {},
        before: (Boolean) -> Unit = {},
        onProgress: (Boolean, Int) -> Unit = { _, _ -> },
    ) = runBlocking { save(target, file, checkpoint, before) { mirror, value -> onProgress(mirror, value) } }

    @Test fun routesBetaRcAndStableToSeparateExactPaths() {
        val rc = ApkTarget.beta(release("3.3.6-rc.1"))
        val root = "https://download.hita.haoyanhit.cn"
        assertEquals("$root/beta/v$NEXT/HITA_v$NEXT.apk", beta.mirrorUrl)
        assertEquals("$root/beta/v3.3.6-rc.1/HITA_v3.3.6-rc.1.apk", rc.mirrorUrl)
        assertEquals("$root/stable/v3.3.6/HITA_v3.3.6.apk", stable.mirrorUrl)
        for (target in listOf(beta, rc, stable)) {
            calls.clear()
            download { reply() }.run(target)
            assertEquals(listOf(target.mirrorUrl), calls)
            assertEquals("abc", file.readText())
        }
    }

    @Test fun stableRequiresExactOriginAndAnIndependentDigest() {
        val asset = GitHubAsset(stable.githubUrl, "HITA_v3.3.6.apk", 3, "uploaded", "sha256:" + beta.sha256)
        assertEquals(stable.mirrorUrl, ApkTarget.fromAsset("3.3.6", asset)?.mirrorUrl)
        listOf(asset.copy(downloadUrl = beta.githubUrl), asset.copy(downloadUrl = stable.githubUrl + "?x"),
            asset.copy(name = "other.apk"), asset.copy(state = "new"), asset.copy(size = 0),
            asset.copy(digest = null), asset.copy(digest = beta.sha256), asset.copy(digest = "sha256:abcd")
        ).forEach { assertNull(ApkTarget.fromAsset("3.3.6", it)) }
        for (name in listOf(NEXT, "3.3.6-rc.1", "../3.3.6", "3.3.6%2f", "v3.3.6")) {
            assertNull(ApkTarget.stable(name, 3, beta.sha256))
        }
    }

    @Test fun stableWithoutManifestBuildCodeStillRequiresAnActualUpgradeAndCorrectName() {
        val signature = "ddfb69251f16682a407d1c3119c476e7f8885e84a9e76ab1a856e9c93386def5"
        val app = UpdateApkVerifier.Identity("cn.limpu.hita", NEXT, CURRENT_CODE, signature, false)
        val apk = app.copy(name = "3.3.6", code = CURRENT_CODE + 1)
        assertTrue(UpdateApkVerifier.compatible(app, apk, stable))
        assertFalse(UpdateApkVerifier.compatible(app, apk.copy(code = CURRENT_CODE), stable))
        assertFalse(UpdateApkVerifier.compatible(app, apk.copy(name = NEXT), stable))
        assertFalse(UpdateApkVerifier.compatible(app, apk.copy(signer = "wrong"), stable))
    }

    @Test fun badMirrorRestartsFromScratchOnGithubExactlyOnce() {
        val failures: List<Request.() -> Response> = listOf(
            { reply(code = 404) }, { reply(code = 503) }, { reply(code = 206) },
            { reply("ab") }, { reply("abcd") }, { reply("xyz") },
            { reply(code = 302, redirect = "https://example.org/other") },
            { throw SocketTimeoutException() },
        )
        for (target in listOf(stable, beta)) for (failure in failures) {
            calls.clear()
            val attempts = mutableListOf<Boolean>()
            download {
                if (calls.size == 1) failure.invoke(this)
                else {
                    assertFalse(file.exists())
                    reply()
                }
            }.run(target, before = { attempts += it })
            assertEquals(listOf(true, false), attempts)
            assertEquals(listOf(target.mirrorUrl, target.githubUrl), calls)
            assertEquals("abc", file.readText())
        }
    }

    @Test fun onlyGitHubCanRedirectToItsAllowedAssets() {
        val asset = "https://release-assets.githubusercontent.com/fixture"
        download {
            when (calls.size) {
                1 -> reply(code = 302, redirect = asset)
                2 -> reply(code = 302, redirect = asset)
                else -> reply()
            }
        }.run()
        assertEquals(listOf(beta.mirrorUrl, beta.githubUrl, asset), calls)
        calls.clear()
        assertThrows(IOException::class.java) {
            download { reply(code = 302, redirect = "https://github.com.example.org/asset") }.run()
        }
        assertEquals(listOf(beta.mirrorUrl, beta.githubUrl), calls)
        assertFalse(file.exists())
    }

    @Test fun tamperingOnBothSourcesNeverLeavesAnInstallableFile() {
        assertThrows(ApkDownload.Mismatch::class.java) { download { reply("xyz") }.run() }
        assertEquals(listOf(beta.mirrorUrl, beta.githubUrl), calls)
        assertFalse(file.exists())
    }

    @Test fun pausedOrReplacedRecommendationBlocksTheFallback() {
        assertThrows(IllegalStateException::class.java) {
            download { reply(code = 503) }.run(before = { mirror ->
                check(BetaInstaller.recommended(release(), { true }) { if (mirror) release() else null })
            })
        }
        assertEquals(listOf(beta.mirrorUrl), calls)
        assertFalse(file.exists())
    }

    @Test fun leavingOrCancellingDuringDownloadDoesNotRetry() {
        var joined = true
        assertThrows(IllegalStateException::class.java) {
            download { reply() }.run(checkpoint = { check(joined) }, onProgress = { _, n -> if (n > 0) joined = false })
        }
        assertEquals(listOf(beta.mirrorUrl), calls)
        assertFalse(file.exists())
        calls.clear()
        val job = download { reply() }
        assertThrows(CancellationException::class.java) {
            job.run(onProgress = { _, n -> if (n > 0) job.cancel() })
        }
        assertEquals(listOf(beta.mirrorUrl), calls)
        assertFalse(file.exists())
    }
}
