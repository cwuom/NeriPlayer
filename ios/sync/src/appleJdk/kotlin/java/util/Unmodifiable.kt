@file:Suppress("PackageDirectoryMismatch")

package java.util

object Collections {
    fun <K, V> unmodifiableMap(values: Map<K, V>): Map<K, V> = object : Map<K, V> by values {}
    fun <T> unmodifiableSet(values: Set<T>): Set<T> = object : Set<T> by values {}
    fun <T> unmodifiableList(values: List<T>): List<T> = object : List<T> by values {}
}
