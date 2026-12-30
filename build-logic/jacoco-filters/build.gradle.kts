plugins {
    `java-library`
}

group = "moe.ouom.wekit.buildLogic"

repositories {
    mavenCentral()
}

dependencies {
    compileOnly("org.jacoco:org.jacoco.core:${libs.versions.jacoco.get()}")
    testImplementation("org.jacoco:org.jacoco.core:${libs.versions.jacoco.get()}")
    testImplementation(libs.junit)
}

java {
    targetCompatibility = JavaVersion.VERSION_17
    sourceCompatibility = JavaVersion.VERSION_17
}
