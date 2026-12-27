plugins {
    id("jacoco")
}

jacoco {
    toolVersion = extensions.getByType<VersionCatalogsExtension>().named("libs").findVersion("jacoco").get().requiredVersion
}

dependencies {
    // 顺序有意义：前面的两个类替换 JaCoCo 里的同名类，认得 Kotlin 2.5 的写法。JaCoCo 支持后删掉
    "jacocoAnt"("moe.ouom.wekit.buildLogic:jacoco-filters")
    "jacocoAnt"("org.jacoco:org.jacoco.ant:${jacoco.toolVersion}")
}
