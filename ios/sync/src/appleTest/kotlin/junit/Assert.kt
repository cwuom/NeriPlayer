@file:Suppress("PackageDirectoryMismatch")

package org.junit.Assert

import kotlin.reflect.KClass
import kotlin.test.assertContentEquals

/* JUnit 4 断言的同名版本；写成包级函数，`import org.junit.Assert.*` 才能照样用 */

fun interface ThrowingRunnable { fun run() }

fun assertEquals(expected: Any?, actual: Any?) = kotlin.test.assertEquals(expected, actual)
fun assertEquals(message: String?, expected: Any?, actual: Any?) = kotlin.test.assertEquals(expected, actual, message)
fun assertEquals(expected: Long, actual: Long) = kotlin.test.assertEquals(expected, actual)
fun assertEquals(message: String?, expected: Long, actual: Long) = kotlin.test.assertEquals(expected, actual, message)
fun assertEquals(expected: Double, actual: Double, delta: Double) = kotlin.test.assertEquals(expected, actual, delta)
fun assertEquals(expected: Float, actual: Float, delta: Float) = kotlin.test.assertEquals(expected, actual, delta)
fun assertEquals(message: String?, expected: Double, actual: Double, delta: Double) = kotlin.test.assertEquals(expected, actual, delta, message)
fun assertEquals(message: String?, expected: Float, actual: Float, delta: Float) = kotlin.test.assertEquals(expected, actual, delta, message)
fun assertNotEquals(unexpected: Any?, actual: Any?) = kotlin.test.assertNotEquals(unexpected, actual)
fun assertNotEquals(message: String?, unexpected: Any?, actual: Any?) = kotlin.test.assertNotEquals(unexpected, actual, message)
fun assertTrue(condition: Boolean) = kotlin.test.assertTrue(condition)
fun assertTrue(message: String?, condition: Boolean) = kotlin.test.assertTrue(condition, message)
fun assertFalse(condition: Boolean) = kotlin.test.assertFalse(condition)
fun assertFalse(message: String?, condition: Boolean) = kotlin.test.assertFalse(condition, message)
fun assertNull(value: Any?) = kotlin.test.assertNull(value)
fun assertNull(message: String?, value: Any?) = kotlin.test.assertNull(value, message)
fun assertNotNull(value: Any?) { kotlin.test.assertNotNull(value) }
fun assertNotNull(message: String?, value: Any?) { kotlin.test.assertNotNull(value, message) }
fun assertSame(expected: Any?, actual: Any?) = kotlin.test.assertSame(expected, actual)
fun assertSame(message: String?, expected: Any?, actual: Any?) = kotlin.test.assertSame(expected, actual, message)
fun assertNotSame(unexpected: Any?, actual: Any?) = kotlin.test.assertNotSame(unexpected, actual)
fun assertArrayEquals(expected: IntArray?, actual: IntArray?) = assertContentEquals(expected, actual)
fun assertArrayEquals(message: String?, expected: IntArray?, actual: IntArray?) = assertContentEquals(expected, actual, message)
fun assertArrayEquals(expected: ByteArray?, actual: ByteArray?) = assertContentEquals(expected, actual)
fun assertArrayEquals(message: String?, expected: ByteArray?, actual: ByteArray?) = assertContentEquals(expected, actual, message)
fun fail(message: String? = null): Nothing = kotlin.test.fail(message)

fun <T : Throwable> assertThrows(type: KClass<T>, block: ThrowingRunnable): T = kotlin.test.assertFailsWith(type) { block.run() }
fun <T : Throwable> assertThrows(message: String?, type: KClass<T>, block: ThrowingRunnable): T = kotlin.test.assertFailsWith(type, message) { block.run() }
fun assertArrayEquals(expected: FloatArray, actual: FloatArray, delta: Float) {
    kotlin.test.assertEquals(expected.size, actual.size)
    for (index in expected.indices) kotlin.test.assertEquals(expected[index], actual[index], delta, "[$index]")
}
