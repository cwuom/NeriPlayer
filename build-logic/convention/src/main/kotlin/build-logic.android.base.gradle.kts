@file:Suppress("UnstableApiUsage")

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.dsl.TestExtension

plugins {
    id("com.android.base")
}

fun CommonExtension.configureAndroidBase() {
    compileSdk {
        version = release(Version.compileSdkVersion) { minorApiLevel = Version.compileSdkMinorVersion }
    }
    ndkVersion = Version.getNdkVersion()

    defaultConfig.minSdk = Version.minSdk

    compileOptions.sourceCompatibility = Version.java
    compileOptions.targetCompatibility = Version.java
}

extensions.findByType(ApplicationExtension::class)?.run {
    configureAndroidBase()
    defaultConfig.targetSdk = Version.targetSdk
}

extensions.findByType(LibraryExtension::class)?.configureAndroidBase()

extensions.findByType(TestExtension::class)?.run {
    configureAndroidBase()
    defaultConfig.targetSdk = Version.targetSdk
}

tasks.withType<Test>().configureEach { failOnLostBackgroundFailures() }
