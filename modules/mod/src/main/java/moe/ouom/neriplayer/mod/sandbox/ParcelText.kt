package moe.ouom.neriplayer.mod.sandbox

import android.os.Parcel
import android.os.Parcelable
import android.os.SharedMemory
import android.system.OsConstants

/** 单次 Binder 事务最多约 1 MB 且整个进程共用，较长的文本改走共享内存 */
class ParcelText(val name: String, val text: String) : Parcelable {
    override fun describeContents(): Int =
        if (text.length > INLINE_CHARS) Parcelable.CONTENTS_FILE_DESCRIPTOR else 0

    override fun writeToParcel(destination: Parcel, flags: Int) {
        destination.writeString(name)
        if (text.length <= INLINE_CHARS) {
            destination.writeInt(INLINE)
            destination.writeString(text)
            return
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        SharedMemory.create("neri-mod", bytes.size).use { memory ->
            val buffer = memory.mapReadWrite()
            try {
                buffer.put(bytes)
            } finally {
                SharedMemory.unmap(buffer)
            }
            memory.setProtect(OsConstants.PROT_READ)
            destination.writeInt(bytes.size)
            memory.writeToParcel(destination, flags)
        }
    }

    companion object CREATOR : Parcelable.Creator<ParcelText> {
        internal const val INLINE_CHARS = 16 * 1024
        private const val INLINE = -1

        override fun createFromParcel(source: Parcel): ParcelText {
            val name = source.readString().orEmpty()
            val size = source.readInt()
            if (size == INLINE) return ParcelText(name, source.readString().orEmpty())
            return SharedMemory.CREATOR.createFromParcel(source).use { memory ->
                val buffer = memory.mapReadOnly()
                try {
                    val bytes = ByteArray(size)
                    buffer.get(bytes)
                    ParcelText(name, String(bytes, Charsets.UTF_8))
                } finally {
                    SharedMemory.unmap(buffer)
                }
            }
        }

        override fun newArray(size: Int): Array<ParcelText?> = arrayOfNulls(size)
    }
}
