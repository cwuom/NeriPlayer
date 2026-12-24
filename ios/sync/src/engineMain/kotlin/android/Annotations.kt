@file:Suppress("PackageDirectoryMismatch")

package kotlinx.parcelize

annotation class Parcelize

@Target(AnnotationTarget.PROPERTY)
annotation class IgnoredOnParcel
