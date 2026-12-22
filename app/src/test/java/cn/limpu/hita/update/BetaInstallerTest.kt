package cn.limpu.hita.update

import cn.limpu.hita.data.repository.CURRENT
import cn.limpu.hita.data.repository.CURRENT_CODE
import cn.limpu.hita.data.repository.HITA_ID
import cn.limpu.hita.data.repository.NEXT
import cn.limpu.hita.data.repository.NEXT_CODE
import cn.limpu.hita.data.repository.release
import cn.limpu.hita.update.BetaApkVerifier.Identity
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BetaInstallerTest {
    @get:Rule val temp = TemporaryFolder()
    private val expected = release()

    @Test fun requiresActiveSubscriptionAndUnchangedManifestAtEveryGate() {
        assertTrue(BetaInstaller.recommended(expected, { true }) { expected })
        assertFalse(BetaInstaller.recommended(expected, { false }) { error("must not contact beta") })
        assertFalse(BetaInstaller.recommended(expected, { true }) { null })
        assertFalse(BetaInstaller.recommended(expected, { true }) { release("3.3.6-rc.1") })
        assertFalse(BetaInstaller.recommended(expected, { true }) { expected.copy(sha256 = "0".repeat(64)) })
        var active = true
        assertFalse(BetaInstaller.recommended(expected, { active }) { active = false; expected })
    }

    @Test fun onlyGithubReleaseRedirectsOverHttps() {
        assertTrue(BetaInstaller.allowed(expected.downloadUrl.toHttpUrl()))
        assertTrue(BetaInstaller.allowed("https://release-assets.githubusercontent.com/a?b=c".toHttpUrl()))
        listOf("http://github.com/a", "https://evil.example.com/", "https://github.com.evil.com/a",
            "https://x@github.com/a", "https://github.com:444/a"
        ).forEach { assertFalse(BetaInstaller.allowed(it.toHttpUrl())) }
    }

    @Test fun validatesActualLengthAndShaOfFileBeforeReadingIdentity() {
        val file = temp.newFile("test.apk")
        file.writeText("abc")
        assertTrue(BetaApkVerifier.hasExpectedBytes(file, expected))
        file.writeText("abd")
        assertFalse(BetaApkVerifier.hasExpectedBytes(file, expected))
        file.writeText("ab")
        assertFalse(BetaApkVerifier.hasExpectedBytes(file, expected))
    }

    @Test fun requiresOfficialNonDebugSignatureExactIdentityAndUpgrade() {
        val signer = "ddfb69251f16682a407d1c3119c476e7f8885e84a9e76ab1a856e9c93386def5"
        val installed = Identity(HITA_ID, CURRENT, CURRENT_CODE, signer, false)
        val apk = Identity(HITA_ID, NEXT, NEXT_CODE, signer, false)
        assertTrue(BetaApkVerifier.compatible(installed, apk, expected))
        listOf(
            apk.copy(id = "$HITA_ID.diag"), apk.copy(name = CURRENT), apk.copy(code = NEXT_CODE + 1),
            apk.copy(signer = null), apk.copy(signer = "wrong"), apk.copy(debuggable = true),
        ).forEach { assertFalse(BetaApkVerifier.compatible(installed, it, expected)) }
        assertFalse(BetaApkVerifier.compatible(installed.copy(code = NEXT_CODE), apk, expected))
        assertFalse(BetaApkVerifier.compatible(installed.copy(signer = "test"), apk.copy(signer = "test"), expected))
    }
}
