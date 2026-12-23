@file:Suppress("PackageDirectoryMismatch")

package org.junit.Assume

fun assumeTrue(message: String, condition: Boolean) = check(condition) { message }
fun assumeNotNull(value: Any?) = checkNotNull(value) { "this machine has no local network" }
