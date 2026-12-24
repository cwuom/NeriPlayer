@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.lang.ref

class WeakReference<T : Any>(value: T) {
    private val reference = kotlin.native.ref.WeakReference(value)

    fun get(): T? = reference.get()
}
