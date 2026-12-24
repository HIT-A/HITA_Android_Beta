package cn.limpu.hita.update

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import cn.limpu.hita.utils.FileProviderUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MirrorUpdateInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test fun backgroundWorkerWillNotTakeBetaOrMalformedStableInput() = runBlocking {
        for (name in listOf("3.3.6-beta.2", "3.3.6-rc.1", "../3.3.5", "3.3.6")) {
            val hash = if (name == "3.3.6") "" else "a".repeat(64)
            val worker = TestListenableWorkerBuilder<StableApkWorker>(app)
                .setInputData(workDataOf("version" to name, "size" to 3L, "sha256" to hash))
                .build()
            assertEquals(ListenableWorker.Result.failure(), worker.doWork())
        }
    }

    @Test fun bothChannelsCanHandOffPrivateFilesUsingContentUris() {
        for (channel in listOf("stable-updates", "beta-updates")) {
            val dir = File(app.cacheDir, channel).apply { mkdirs() }
            val file = File.createTempFile("handoff", ".apk", dir)
            try {
                val sample = "handoff".toByteArray()
                file.writeBytes(sample)
                val uri = FileProviderUtils.getUriForFile(app, file)
                assertEquals("content", uri.scheme)
                assertEquals(app.packageName + ".fileprovider", uri.authority)
                assertArrayEquals(sample, app.contentResolver.openInputStream(uri)?.use { it.readBytes() })
            } finally {
                file.delete()
            }
        }
    }
}
