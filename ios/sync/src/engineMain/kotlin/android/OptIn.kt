@file:Suppress("PackageDirectoryMismatch")

package androidx.annotation

import kotlin.reflect.KClass

@Target(AnnotationTarget.FILE, AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
annotation class OptIn(@Suppress("unused") vararg val markerClass: KClass<out Annotation>)
