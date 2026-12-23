@file:Suppress("PackageDirectoryMismatch", "FunctionName")

package moe.ouom.neriplayer.kmp.jdk

/** `LinkedHashMap(容量, 装填率, true)`：每次取用都挪到最后，最前面的就是最久没用的 */
fun <K, V : Any> LinkedHashMap(@Suppress("UNUSED_PARAMETER") capacity: Int, @Suppress("UNUSED_PARAMETER") loadFactor: Float, accessOrder: Boolean): MutableMap<K, V> {
    require(accessOrder) { "use the plain map" }
    return RecentlyUsedMap(HashMap())
}

private class RecentlyUsedMap<K, V : Any>(private val map: HashMap<K, V>) : MutableMap<K, V> by map {
    override fun get(key: K): V? = map.remove(key)?.also { map[key] = it }
    override fun put(key: K, value: V): V? = map.remove(key).also { map[key] = value }
}
