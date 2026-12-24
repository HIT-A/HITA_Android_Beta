package cn.limpu.hita.update

import cn.limpu.hita.data.repository.ApkTarget
import cn.limpu.hita.data.repository.CURRENT
import cn.limpu.hita.data.repository.CURRENT_CODE
import cn.limpu.hita.data.repository.HITA_ID
import cn.limpu.hita.data.repository.NEXT
import cn.limpu.hita.data.repository.NEXT_CODE
import cn.limpu.hita.data.repository.release
import cn.limpu.hita.update.UpdateApkVerifier.Identity
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BetaInstallerTest {
    @get:Rule val temp = TemporaryFolder()
    private val expected = release()
    private val target = ApkTarget.beta(expected)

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
        assertTrue(ApkDownload.allowedGithub(expected.downloadUrl.toHttpUrl()))
        assertTrue(ApkDownload.allowedGithub("https://release-assets.githubusercontent.com/a?b=c".toHttpUrl()))
        listOf("http://github.com/a", "https://evil.example.com/", "https://github.com.evil.com/a",
            "https://x@github.com/a", "https://github.com:444/a"
        ).forEach { assertFalse(ApkDownload.allowedGithub(it.toHttpUrl())) }
    }

    @Test fun validatesActualLengthAndShaOfFileBeforeReadingIdentity() {
        val file = temp.newFile("test.apk")
        file.writeText("abc")
        assertTrue(UpdateApkVerifier.hasExpectedBytes(file, target))
        file.writeText("abd")
        assertFalse(UpdateApkVerifier.hasExpectedBytes(file, target))
        file.writeText("ab")
        assertFalse(UpdateApkVerifier.hasExpectedBytes(file, target))
    }

    @Test fun requiresOfficialNonDebugSignatureExactIdentityAndUpgrade() {
        val signer = "ddfb69251f16682a407d1c3119c476e7f8885e84a9e76ab1a856e9c93386def5"
        val installed = Identity(HITA_ID, CURRENT, CURRENT_CODE, signer, false)
        val apk = Identity(HITA_ID, NEXT, NEXT_CODE, signer, false)
        assertTrue(UpdateApkVerifier.compatible(installed, apk, target))
        listOf(
            apk.copy(id = "$HITA_ID.diag"), apk.copy(name = CURRENT), apk.copy(code = NEXT_CODE + 1),
            apk.copy(signer = null), apk.copy(signer = "wrong"), apk.copy(debuggable = true),
        ).forEach { assertFalse(UpdateApkVerifier.compatible(installed, it, target)) }
        assertFalse(UpdateApkVerifier.compatible(installed.copy(code = NEXT_CODE), apk, target))
        assertFalse(UpdateApkVerifier.compatible(installed.copy(signer = "test"), apk.copy(signer = "test"), target))
    }
}
