package cn.limpu.hita.data.repository

import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

internal enum class BetaProblem { NETWORK, TLS, RATE_LIMIT, SERVICE, INVALID }

internal class BetaFeedException(
    val problem: BetaProblem,
    val status: Int? = null,
    cause: Exception? = null,
) : Exception(problem.name, cause) {
    val retryable get() = problem == BetaProblem.NETWORK || status == 408 || (status ?: 0) in 500..599
}

/** 解析与传输分开。非法 UTF-8、截断 JSON 等解析错误也可能是 IOException，不能触发换源。 */
internal fun <T> readBetaJson(
    client: OkHttpClient, request: Request, limit: Int, parse: (ByteArray) -> T,
): T {
    val bytes = try {
        client.newCall(request).execute().use { response ->
            if (response.code != 200) {
                val limited = response.code == 429 || (response.code == 403 &&
                    (response.header("X-RateLimit-Remaining") == "0" || response.header("Retry-After") != null))
                throw BetaFeedException(if (limited) BetaProblem.RATE_LIMIT else BetaProblem.SERVICE, response.code)
            }
            val body = response.body ?: throw BetaFeedException(BetaProblem.INVALID)
            val source = body.source()
            if (source.request(limit + 1L)) throw BetaFeedException(BetaProblem.INVALID)
            source.readByteArray()
        }
    } catch (e: IOException) {
        val tls = e is SSLHandshakeException || e is SSLPeerUnverifiedException ||
            e.cause is CertificateException
        throw BetaFeedException(if (tls) BetaProblem.TLS else BetaProblem.NETWORK, cause = e)
    }
    return try {
        parse(bytes)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw BetaFeedException(BetaProblem.INVALID, cause = e)
    }
}

internal class BetaManifestSource(
    private val client: OkHttpClient,
    private val report: (String, BetaFeedException) -> Unit = { _, _ -> },
) {
    private val contents = Request.Builder()
        .url("https://api.github.com/repos/$BETA_REPO/contents/update.json?ref=main")
        .header("Accept", "application/vnd.github.raw+json")
        .header("Cache-Control", "no-cache, no-store")
        .build()
    private val raw = Request.Builder()
        .url("https://raw.githubusercontent.com/$BETA_REPO/main/update.json")
        .header("Cache-Control", "no-cache, no-store")
        .build()

    /** 两个入口指向同一份文件。停发是有效结果，不能再去备用入口找旧推荐。 */
    fun current(mayContinue: () -> Boolean = { true }): BetaRelease? = try {
        confirm(mayContinue)
    } catch (e: BetaFeedException) {
        if (!e.retryable) throw e
        if (mayContinue()) read("raw", raw) else null
    }

    /** 交给安装器前只接受主接口的最新确认，避免停发时使用尚未同步的备用响应。 */
    fun confirm(mayContinue: () -> Boolean): BetaRelease? =
        if (mayContinue()) read("contents", contents) else null

    private fun read(stage: String, request: Request): BetaRelease? = try {
        readBetaJson(client, request, BetaManifest.LIMIT) { BetaManifest.read(it.inputStream()) }
    } catch (e: BetaFeedException) {
        report(stage, e)
        throw e
    }
}
