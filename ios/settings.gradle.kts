pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

check(file("../np-submodule/NeriPlayer-Core/native/CMakeLists.txt").isFile) {
    "np-submodule/NeriPlayer-Core is empty. Run: git submodule update --init --recursive"
}

rootProject.name = "NeriPlayer-iOS"

include(":core", ":lan", ":mods", ":sync")
