@file:Suppress("PackageDirectoryMismatch")

package org.robolectric.annotation

annotation class Config(val sdk: IntArray = [], val manifest: String = "") {
    companion object {
        const val NONE = "--none"
    }
}
