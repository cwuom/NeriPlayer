@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent.atomic

class AtomicInteger(initial: Int = 0) {
    private val state = kotlin.concurrent.atomics.AtomicInt(initial)
    fun get(): Int = state.load()
    fun set(value: Int) = state.store(value)
    fun incrementAndGet(): Int = state.addAndFetch(1)
    fun decrementAndGet(): Int = state.addAndFetch(-1)
    fun getAndIncrement(): Int = state.fetchAndAdd(1)

    fun updateAndGet(update: (Int) -> Int): Int {
        while (true) {
            val old = state.load()
            val new = update(old)
            if (state.compareAndSet(old, new)) return new
        }
    }

    fun accumulateAndGet(value: Int, combine: (Int, Int) -> Int): Int = updateAndGet { combine(it, value) }
}
