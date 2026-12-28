// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.ksp) apply false
}

val verifyModuleBoundaries = tasks.register<Exec>("verifyModuleBoundaries") {
    group = "verification"
    description = "Check library dependency direction and owned source budgets."
    workingDir(rootDir)
    commandLine("python3", "-B", "tools_pub/quality/module_boundaries.py")
}

val verifyFunctionLength = tasks.register<Exec>("verifyFunctionLength") {
    group = "verification"
    description = "Fail on new long Kotlin functions and on baselined functions that grow."
    workingDir(rootDir)
    commandLine("python3", "-B", "tools_pub/quality/function_length.py")
}

val verifyDomainDependencyBudget = tasks.register<Exec>("verifyDomainDependencyBudget") {
    group = "verification"
    description = "Fail when domain dependency allowlist entries grow without a written reason."
    workingDir(rootDir)
    commandLine("python3", "-B", "tools_pub/quality/domain_dependency_budget.py")
}

val verifyGodObjectBudget = tasks.register<Exec>("verifyGodObjectBudget") {
    group = "verification"
    description = "Fail when tracked god objects gain state, extension files or lines."
    workingDir(rootDir)
    commandLine("python3", "-B", "tools_pub/quality/god_objects.py")
}

val verifyTestReflectionBudget = tasks.register<Exec>("verifyTestReflectionBudget") {
    group = "verification"
    description = "Fail when tests gain reflective lookups of non-public members."
    workingDir(rootDir)
    commandLine("python3", "-B", "tools_pub/quality/reflection_budget.py")
}

val verifyMaintainabilityScore = tasks.register<Exec>("verifyMaintainabilityScore") {
    group = "verification"
    description = "Fail when the maintainability score drops below its ratcheted floor."
    workingDir(rootDir)
    commandLine("python3", "-B", "tools_pub/quality/maintainability_score.py")
}

val verifyLint = tasks.register("verifyLint") {
    group = "verification"
    description = "Run Android lint for the app and every owned library module."
    dependsOn(":app:lintDebug")
    rootProject.file("gradle/owned-modules.txt").readLines().filter { it.isNotBlank() }
        .forEach { dependsOn("$it:lintDebug") }
}

tasks.register("verifyModularization") {
    group = "verification"
    description = "Run app and library tests, combined CRAP coverage, lint and module boundary checks."
    dependsOn(verifyModuleBoundaries, verifyFunctionLength, verifyDomainDependencyBudget, verifyGodObjectBudget)
    dependsOn(verifyTestReflectionBudget, verifyMaintainabilityScore)
    dependsOn(":app:verifyDomainDependencies", ":app:verifyCrap", verifyLint)
    dependsOn(gradle.includedBuild("build-logic").task(":convention:test"))
    dependsOn(gradle.includedBuild("build-logic").task(":jacoco-filters:test"))
}
