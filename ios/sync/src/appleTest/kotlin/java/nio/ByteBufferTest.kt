@file:Suppress("PackageDirectoryMismatch")

package java.nio

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ByteBufferTest {
    @Test
    fun bothOrdersReadAndWriteTheSameValues() {
        for (order in ByteOrder.entries) {
            val buffer = ByteBuffer.allocate(18).order(order)
            buffer.putShort(-2).putInt(0x01020304).putFloat(-0.75f).putLong(0x0102030405060708)
            buffer.flip()
            assertEquals(-2, buffer.getShort(0))
            assertEquals(0x01020304, buffer.getInt(2))
            assertEquals(-0.75f, buffer.getFloat(6))
            buffer.position()
            assertEquals(18, buffer.remaining())
        }
        val big = ByteBuffer.allocate(4).putInt(0x01020304).array()
        assertContentEquals(byteArrayOf(1, 2, 3, 4), big)
        assertContentEquals(byteArrayOf(4, 3, 2, 1), ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0x01020304).array())
        assertEquals(0x04030201, ByteBuffer.wrap(big).order(ByteOrder.LITTLE_ENDIAN).int)
        assertEquals(0x0403020104030201, ByteBuffer.wrap(big + big).order(ByteOrder.LITTLE_ENDIAN).long)
        assertEquals(ByteOrder.BIG_ENDIAN, ByteBuffer.wrap(big).order(ByteOrder.LITTLE_ENDIAN).duplicate().order())
    }
}
