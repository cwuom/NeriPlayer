@file:Suppress("PackageDirectoryMismatch")

package org.junit.Assume

fun assumeTrue(message: String, condition: Boolean) = check(condition) { message }
