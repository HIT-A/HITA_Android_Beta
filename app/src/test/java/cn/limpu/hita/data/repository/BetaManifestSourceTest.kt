package cn.limpu.hita.data.repository

import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

class BetaManifestSourceTest {
    private val api = "https://api.github.com/repos/HIT-A/HITA_Android_Beta/contents/update.json?ref=main"
    private val raw = "https://raw.githubusercontent.com/HIT-A/HITA_Android_Beta/main/update.json"
    private val pause = """{"schemaVersion":1,"channel":"beta","applicationId":"cn.limpu.hita","enabled":false,"release":null}"""
    private val calls = mutableListOf<String>()

    private fun Request.reply(code: Int = 200, body: String = manifest()) = Response.Builder()
        .request(this).protocol(Protocol.HTTP_1_1).message("test").code(code)
        .body(body.toResponseBody()).build()

    private fun source(answer: Request.() -> Response) = BetaManifestSource(
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls += request.url.toString()
            assertEquals("no-cache, no-store", request.header("Cache-Control"))
            assertNull(request.header("Authorization"))
            assertNull(request.header("Cookie"))
            request.answer()
        }.build()
    )

    @Test fun usesContentsRawMediaTypeAndRereadsBeforeInstall() {
        val reader = source {
            assertEquals("application/vnd.github.raw+json", header("Accept"))
            if (calls.size == 1) reply() else reply(body = pause)
        }
        val candidate = reader.current()
        assertEquals(release(), candidate)
        assertNull(reader.confirm { true })
        assertNull(reader.current())
        assertEquals(listOf(api, api, api), calls)
    }

    @Test fun transientFailuresTryRawOnlyOnce() {
        for (failure in listOf(408, 500, 502, 503, 504, 0, -1)) {
            calls.clear()
            val reader = source {
                when {
                    url.toString() == raw -> reply()
                    failure == 0 -> throw SocketTimeoutException()
                    failure == -1 -> throw SocketException("reset")
                    else -> reply(failure)
                }
            }
            assertEquals(release(), reader.current())
            assertEquals(listOf(api, raw), calls)
        }
        calls.clear()
        assertNull(source { if (calls.size == 1) reply(502) else reply(body = pause) }.current())
        assertEquals(listOf(api, raw), calls)
    }

    @Test fun neverSwitchOnRejectedResponsesOrCertificateErrors() {
        for (code in listOf(206, 301, 302, 403, 404, 429, 0, -1)) {
            calls.clear()
            val error = assertThrows(BetaFeedException::class.java) {
                source {
                    when (code) {
                        0 -> throw SSLHandshakeException("invalid chain")
                        -1 -> throw SSLPeerUnverifiedException("peer")
                        else -> reply(code)
                    }
                }.current()
            }
            if (code == 429) assertEquals(BetaProblem.RATE_LIMIT, error.problem)
            if (code <= 0) assertEquals(BetaProblem.TLS, error.problem)
            assertEquals(listOf(api), calls)
        }
    }

    @Test fun invalidJsonCannotResurrectAPreviousRecommendation() {
        for (bad in listOf("{", manifest().dropLast(2), manifest() + " ".repeat(16384), "<html>")) {
            calls.clear()
            val reader = source { reply(body = bad) }
            assertEquals(BetaProblem.INVALID, assertThrows(BetaFeedException::class.java) { reader.current() }.problem)
            assertEquals(listOf(api), calls)
        }
    }

    @Test fun exitAndCancellationStopPendingRequests() {
        var active = false
        val reader = source { active = false; reply(503) }
        assertNull(reader.current { active })
        assertNull(reader.confirm { active })
        assertTrue(calls.isEmpty())
        active = true
        assertNull(reader.current { active })
        assertEquals(listOf(api), calls)
        assertThrows(CancellationException::class.java) { source { throw CancellationException() }.current() }
        assertEquals(listOf(api, api), calls)
    }

    @Test fun outageFailsClosedAndFinalConfirmationAlwaysUsesContents() {
        val reader = source { throw SocketTimeoutException() }
        val failure = assertThrows(BetaFeedException::class.java) { reader.current() }
        assertEquals(BetaProblem.NETWORK, failure.problem)
        assertEquals(listOf(api, raw), calls)
        calls.clear()
        assertThrows(BetaFeedException::class.java) { source { reply(503) }.confirm { true } }
        assertEquals(listOf(api), calls)
    }
}
