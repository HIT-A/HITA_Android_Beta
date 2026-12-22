package cn.limpu.hita.data.repository

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.time.LocalDateTime

internal const val HITA_ID = "cn.limpu.hita"
internal const val BETA_REPO = "HIT-A/HITA_Android_Beta"

/** 对应分发仓 docs/manifest.md。暂停用 null 表示，非法清单抛出异常，不沿用历史推荐。 */
internal data class BetaRelease(
    val versionName: String,
    val versionCode: Long,
    val sizeBytes: Long,
    val sha256: String,
    val sourceCommit: String,
    val publishedAt: String,
    val downloadUrl: String,
) {
    val fileName get() = "HITA_v$versionName.apk"
}

internal object BetaManifest {
    private const val LIMIT = 16 * 1024
    private const val PART = "(?:0|[1-9][0-9]{0,8})"
    private val version = Regex("""$PART\.$PART\.$PART-(?:beta|rc)\.[1-9][0-9]{0,8}""")
    private val utc = Regex("""[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z""")

    fun read(input: InputStream): BetaRelease? {
        val bytes = ByteArray(LIMIT + 1)
        var length = 0
        while (length <= LIMIT) {
            val count = input.read(bytes, length, bytes.size - length)
            if (count < 0) break
            length += count
        }
        require(length <= LIMIT)
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, length)).toString()
        require(!text.startsWith('\uFEFF'))
        var enabled: Boolean? = null
        var release: BetaRelease? = null
        JsonReader(StringReader(text)).use { reader ->
            reader.fields(5) { key ->
                when (key) {
                    "schemaVersion" -> require(reader.positiveInt() == 1L)
                    "channel" -> require(reader.string() == "beta")
                    "applicationId" -> require(reader.string() == HITA_ID)
                    "enabled" -> enabled = reader.nextBoolean()
                    "release" -> if (reader.peek() == JsonToken.NULL) reader.nextNull()
                        else release = readRelease(reader)
                    else -> error("Unknown manifest field")
                }
            }
            require(reader.peek() == JsonToken.END_DOCUMENT && enabled == (release != null))
        }
        return release
    }

    private fun readRelease(reader: JsonReader): BetaRelease {
        val values = mutableMapOf<String, String>()
        var code = 0L
        var size = 0L
        reader.fields(7) { key ->
            when (key) {
                "versionCode" -> code = reader.positiveInt()
                "sizeBytes" -> size = reader.positiveInt()
                "versionName", "sha256", "sourceCommit", "publishedAt", "downloadUrl" ->
                    values[key] = reader.string()
                else -> error("Unknown release field")
            }
        }
        val name = values.getValue("versionName")
        val timestamp = values.getValue("publishedAt")
        val url = values.getValue("downloadUrl")
        require(version.matches(name))
        require(url == "https://github.com/$BETA_REPO/releases/download/v$name/HITA_v$name.apk")
        require(utc.matches(timestamp) && LocalDateTime.parse(timestamp.dropLast(1)).year > 0)
        return BetaRelease(
            name, code, size,
            values.getValue("sha256").also { require(it.matches(Regex("[0-9a-f]{64}"))) },
            values.getValue("sourceCommit").also { require(it.matches(Regex("[0-9a-f]{40}"))) },
            timestamp, url,
        )
    }

    private inline fun JsonReader.fields(count: Int, read: (String) -> Unit) {
        val keys = mutableSetOf<String>()
        beginObject()
        while (hasNext()) {
            val key = nextName()
            require(keys.add(key))
            read(key)
        }
        endObject()
        require(keys.size == count)
    }

    private fun JsonReader.string(): String {
        require(peek() == JsonToken.STRING)
        return nextString()
    }

    private fun JsonReader.positiveInt(): Long {
        require(peek() == JsonToken.NUMBER)
        return nextString().toInt().also { require(it > 0) }.toLong()
    }
}
