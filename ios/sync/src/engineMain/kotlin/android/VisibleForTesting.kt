@file:Suppress("PackageDirectoryMismatch")

package androidx.annotation

annotation class VisibleForTesting(val otherwise: Int = 2)

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION)
annotation class StringRes
