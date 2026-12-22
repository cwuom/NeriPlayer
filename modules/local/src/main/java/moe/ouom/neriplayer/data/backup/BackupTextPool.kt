package moe.ouom.neriplayer.data.backup

import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import moe.ouom.neriplayer.data.model.transfer.TransferFailureKind
import moe.ouom.neriplayer.data.model.transfer.TransferIOException

/**
 * 同一段歌词会在歌单、历史、登记表和旧歌词里各写一遍，读取时让它们共用一个字符串。
 * 容量按真正留在内存里的文字计算，重复的内容只算一次，所以文件大小不代表需要的内存。
 */
internal class BackupTextPool(private val maxBytes: Long?) : TypeAdapter<String?>() {
    private val texts = HashMap<String, String>()
    private var bytes = 0L

    override fun read(reader: JsonReader): String? = when (reader.peek()) {
        JsonToken.NULL -> { reader.nextNull(); null }
        JsonToken.BOOLEAN -> share(reader.nextBoolean().toString())
        else -> share(reader.nextString())
    }

    override fun write(writer: JsonWriter, value: String?) {
        writer.value(value)
    }

    private fun share(text: String): String {
        texts[text]?.let { return it }
        bytes += TEXT_OVERHEAD_BYTES + text.length.toLong() * Char.SIZE_BYTES
        if (maxBytes != null && bytes > maxBytes) throw backupExceedsMemory("Backup text budget exceeded")
        texts[text] = text
        return text
    }

    private companion object {
        // 字符串对象、数组头和查找表里的一项
        const val TEXT_OVERHEAD_BYTES = 96L
    }
}

internal fun backupExceedsMemory(message: String) = TransferIOException(TransferFailureKind.BACKUP_EXCEEDS_MEMORY, message)
