import org.gradle.api.tasks.testing.Test

plugins {
    id("build-logic.android.feature-library")
    id("build-logic.android.module-quality")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "moe.ouom.neriplayer.mod"
    buildFeatures.aidl = true
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild {
            cmake { arguments += "-DANDROID_STL=c++_static" }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}

neriCoreAssets("mod/assets")

// JVM 测试直接跑真正的 QuickJS 和预加载脚本，不用假引擎。没装 CMake 的机器会跳过这些用例
val hostEngineDirectory = layout.buildDirectory.dir("host-engine")
val buildHostScriptEngine = tasks.register<Exec>("buildHostScriptEngine") {
    inputs.dir(layout.projectDirectory.dir("src/main/cpp"))
    outputs.dir(hostEngineDirectory)
    environment("JAVA_HOME", System.getProperty("java.home"))
    commandLine(
        "python3", "-B", rootProject.file("tools_pub/mod/build_host_engine.py"),
        "--source", layout.projectDirectory.dir("src/main/cpp").asFile,
        "--output", hostEngineDirectory.get().asFile,
    )
}
tasks.withType<Test>().configureEach {
    dependsOn(buildHostScriptEngine)
    inputs.dir(hostEngineDirectory)
    systemProperty("neri.mod.hostEngineDirectory", hostEngineDirectory.get().asFile.absolutePath)
    // 示例模组和类型声明就是对外承诺的写法，每次改动都要能原样跑通
    mapOf(
        "neri.mod.assets" to neriCore("mod/assets/mod"),
        "neri.mod.examples" to neriCore("mod/examples"),
        "neri.mod.docs" to rootProject.layout.projectDirectory.dir("docs/mod"),
    ).forEach { (property, directory) ->
        inputs.dir(directory).withPathSensitivity(PathSensitivity.RELATIVE)
        systemProperty(property, directory.asFile.absolutePath)
    }
}

dependencies {
    implementation(project(":common"))
    implementation(project(":model"))
    implementation(project(":network"))
    implementation(libs.androidx.annotation)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.okhttp.tls)
}
