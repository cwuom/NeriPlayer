@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.lang.ref

class WeakReference<T : Any>(value: T?) {
    private val reference = value?.let { kotlin.native.ref.WeakReference(it) }

    fun get(): T? = reference?.get()
}
