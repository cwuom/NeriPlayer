@file:Suppress("PackageDirectoryMismatch")

package androidx.annotation

// 官方的注解库在苹果平台上没有它
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION)
annotation class StringRes
