@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

import moe.ouom.neriplayer.kmp.jdk.synchronized

/** 遍历看到的是那一刻的快照 */
class CopyOnWriteArrayList<T> : AbstractMutableList<T>() {
    @kotlin.concurrent.Volatile
    private var values: List<T> = emptyList()

    private fun change(update: MutableList<T>.() -> Unit) = synchronized(this) { values = values.toMutableList().apply(update) }

    override val size: Int get() = values.size
    override fun get(index: Int): T = values[index]
    override fun iterator(): MutableIterator<T> = values.toMutableList().iterator()
    override fun add(element: T): Boolean = true.also { change { add(element) } }
    override fun add(index: Int, element: T) = change { add(index, element) }
    override fun set(index: Int, element: T): T = get(index).also { change { set(index, element) } }
    override fun removeAt(index: Int): T = get(index).also { change { removeAt(index) } }
    override fun clear() = change { clear() }
}
