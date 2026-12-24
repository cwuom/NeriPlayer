@file:Suppress("PackageDirectoryMismatch")

package java.io

class SequenceInputStream(private val parts: Iterator<InputStream>) : InputStream() {
    private var current: InputStream? = null

    private fun advance(): Boolean {
        current?.close()
        current = if (parts.hasNext()) parts.next() else null
        return current != null
    }

    override fun read(): Int {
        while (current != null || advance()) {
            val value = current!!.read()
            if (value >= 0) return value
            advance() || return -1
        }
        return -1
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        while (current != null || advance()) {
            val count = current!!.read(bytes, offset, length)
            if (count >= 0) return count
            advance() || return -1
        }
        return -1
    }

    override fun close() { while (advance()) Unit }
}
