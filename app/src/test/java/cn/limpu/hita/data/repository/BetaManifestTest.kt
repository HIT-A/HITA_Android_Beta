package cn.limpu.hita.data.repository

import cn.limpu.hita.data.model.GitHubAsset
import cn.limpu.hita.data.model.GitHubRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

internal const val NEXT = "3.3.6-beta.2"
internal const val NEXT_CODE = 2026122302L
internal const val CURRENT = "3.3.6-beta.1"
internal const val CURRENT_CODE = 2026122301L

internal fun manifest(name: String = NEXT): String = """
    {"schemaVersion":1,"channel":"beta","applicationId":"cn.limpu.hita","enabled":true,"release":{
    "versionName":"$name","versionCode":2026122302,"sizeBytes":3,
    "sha256":"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
    "sourceCommit":"0123456789abcdef0123456789abcdef01234567",
    "publishedAt":"2026-12-23T12:34:56Z",
    "downloadUrl":"https://github.com/HIT-A/HITA_Android_Beta/releases/download/v$name/HITA_v$name.apk"}}
""".trimIndent()

internal fun release(name: String = NEXT) = requireNotNull(BetaManifest.read(manifest(name).byteInputStream()))

class BetaManifestTest {
    private val paused = """{"schemaVersion":1,"channel":"beta","applicationId":"cn.limpu.hita","enabled":false,"release":null}"""

    @Test fun recognizesPauseAndStrictRelease() {
        assertNull(BetaManifest.read(paused.byteInputStream()))
        assertEquals(NEXT_CODE, release().versionCode)
        assertEquals("HITA_v3.3.6-rc.10.apk", release("3.3.6-rc.10").fileName)
        assertEquals(NEXT, BetaManifest.read(manifest().padEnd(16384).byteInputStream())?.versionName)
    }

    @Test fun rejectsUntrustedStructureOrEncoding() {
        val json = manifest()
        listOf(
            json.replace("true", "false"), paused.replace("false", "true"),
            json.replace("true", "\"true\""), json.replace("schemaVersion\":1", "schemaVersion\":2"),
            json.replace(":\"beta\"", ":\"stable\""), json.replace(HITA_ID, "$HITA_ID.diag"),
            json.replaceFirst("{", """{"enabled":true,"""), json.replaceFirst("{", """{"unknown":1,"""),
            json.replace("\"sizeBytes\":3", """"sizeBytes":4,"sizeBytes":3"""),
            json.replace("\"sha256\"", "\"digest\""),
            json.replace("2026122302", "\"2026122302\""),
            json.replace("2026122302", "2147483648"), json.replace("2026122302", "1e9"),
            json.replace(":3,", ":0,"), json.replace(":3,", ":3.0,"),
            json.replace("ba7816bf", "BA7816BF"), json.replace("0123456789", "012345678g"),
            json.replace("12-23", "02-30"), json.replace("12:34:56", "24:00:00"),
            json.replace("56Z", "56+00:00"), json.replace("56Z", "56.000Z"),
            json.padEnd(16385), "\uFEFF$json", "$json{}", "", "{",
        ).forEach { value ->
            assertThrows(Exception::class.java) { BetaManifest.read(value.byteInputStream()) }
        }
        assertThrows(Exception::class.java) {
            BetaManifest.read((manifest().toByteArray() + 0xff.toByte()).inputStream())
        }
    }

    @Test fun rejectsVersionAndDownloadSubstitution() {
        listOf("3.3.6", "v3.3.6-beta.2", "3.3.6-alpha.1", "3.3.6-beta.0", "3.3.6-RC.2",
            "03.3.6-beta.1", "3.3.6-beta.01", "3.3.6-rc.1000000000"
        ).forEach { name -> assertThrows(Exception::class.java) { release(name) } }
        listOf(
            manifest().replace("https:", "http:"), manifest().replace("github.com", "github.com.evil"),
            manifest().replace("_Beta", ""), manifest().replace(".apk", ".apk?url=elsewhere"),
            manifest().replace("/v$NEXT/", "/v$CURRENT/"), manifest().replace("HITA_v", "HITA_diag_v"),
        ).forEach { assertThrows(Exception::class.java) { BetaManifest.read(it.byteInputStream()) } }
    }

    @Test fun requiresMatchingPublicPrereleaseAndUploadedAsset() {
        val candidate = release()
        val apk = GitHubAsset(candidate.downloadUrl, candidate.fileName, candidate.sizeBytes, "uploaded")
        val record = GitHubRelease(
            tagName = "v$NEXT", draft = false, prerelease = true, body = "公测说明",
            publishedAt = candidate.publishedAt, assets = listOf(GitHubAsset(name = "extra.apk"), apk),
        )
        assertEquals("公测说明", BetaFeed.fromMetadata(candidate, record, "ok").updateLog)
        listOf(
            record.copy(draft = true), record.copy(prerelease = false), record.copy(prerelease = null),
            record.copy(tagName = "v$CURRENT"), record.copy(publishedAt = null),
            record.copy(assets = listOf(apk, apk)), record.copy(assets = listOf(apk.copy(state = "new"))),
            record.copy(assets = listOf(apk.copy(size = 999))),
            record.copy(assets = listOf(apk.copy(digest = "sha256:" + "0".repeat(64)))),
            record.copy(assets = listOf(apk.copy(downloadUrl = "https://example.org/foo.apk"))),
        ).forEach {
            assertThrows(Exception::class.java) { BetaFeed.fromMetadata(candidate, it, "ok") }
        }
    }
}
