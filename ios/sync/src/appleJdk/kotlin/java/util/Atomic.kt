@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent.atomic

class AtomicReference<T>(initial: T) {
    @Suppress("UNCHECKED_CAST")
    constructor() : this(null as T)

    private val state = kotlin.concurrent.atomics.AtomicReference(initial)

    fun get(): T = state.load()
    fun set(value: T) = state.store(value)
    fun getAndSet(value: T): T = state.exchange(value)
    fun compareAndSet(expected: T, value: T): Boolean = state.compareAndSet(expected, value)
}

class AtomicBoolean(initial: Boolean = false) {
    private val state = kotlin.concurrent.atomics.AtomicBoolean(initial)
    fun get(): Boolean = state.load()
    fun set(value: Boolean) = state.store(value)
    fun getAndSet(value: Boolean): Boolean = state.exchange(value)
    fun compareAndSet(expected: Boolean, value: Boolean): Boolean = state.compareAndSet(expected, value)
}

class AtomicLong(initial: Long = 0) {
    private val state = kotlin.concurrent.atomics.AtomicLong(initial)
    fun get(): Long = state.load()
    fun set(value: Long) = state.store(value)
    fun incrementAndGet(): Long = state.addAndFetch(1)
    fun getAndIncrement(): Long = state.fetchAndAdd(1)
    fun addAndGet(change: Long): Long = state.addAndFetch(change)
    fun getAndAdd(change: Long): Long = state.fetchAndAdd(change)
    fun getAndSet(value: Long): Long = state.exchange(value)
}
