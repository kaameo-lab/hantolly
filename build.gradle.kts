// SPDX-FileCopyrightText: 2026 Jinsu Hong
// SPDX-License-Identifier: AGPL-3.0-only

import org.gradle.api.artifacts.ProjectDependency
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.spring.dependency.management) apply false
}

val apacheModules = setOf("hantolly-api-model", "hantolly-sdk")
val agplModules = setOf("hantolly-ledger", "hantolly-metering", "hantolly-api", "hantolly-proof")

val serverJavaVersion = libs.versions.java.server.get().toInt()
val sdkJavaVersion = libs.versions.java.sdk.get().toInt()
val kotlinJvmPluginId = libs.plugins.kotlin.jvm.get().pluginId
val depMgmtPluginId = libs.plugins.spring.dependency.management.get().pluginId
val junitLauncher = libs.junit.platform.launcher

allprojects {
    group = "com.hantolly"
    version = "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = kotlinJvmPluginId)
    apply(plugin = depMgmtPluginId)

    val isSdkModule = name in apacheModules
    val targetVersion = if (isSdkModule) sdkJavaVersion else serverJavaVersion

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(serverJavaVersion))
        }
    }

    tasks.withType<JavaCompile> {
        options.release.set(targetVersion)
    }

    extensions.configure<KotlinJvmProjectExtension> {
        compilerOptions {
            jvmTarget.set(JvmTarget.fromTarget(targetVersion.toString()))
            freeCompilerArgs.addAll(
                "-Xjsr305=strict",
                "-Xannotation-default-target=param-property",
                "-Xjdk-release=$targetVersion",
            )
        }
    }

    dependencies {
        add("testImplementation", kotlin("test-junit5"))
        add("testRuntimeOnly", junitLauncher)
    }

    tasks.withType<Test> {
        useJUnitPlatform()
    }
}

val verifyLicenseBoundary = tasks.register("verifyLicenseBoundary") {
    group = "verification"
    description = "Verifies Apache-2.0 modules never depend on AGPL-3.0 modules and hantolly-ledger stays web-free."

    doLast {
        val violations = mutableListOf<String>()

        subprojects.filter { it.name in apacheModules }.forEach { proj ->
            proj.configurations.forEach { cfg ->
                cfg.dependencies.withType(ProjectDependency::class.java).forEach { dep ->
                    if (dep.name in agplModules) {
                        violations += "License violation: Apache-2.0 module '${proj.name}' depends on AGPL-3.0 module '${dep.name}' (configuration '${cfg.name}')"
                    }
                }
            }
        }

        project(":hantolly-ledger").configurations.forEach { cfg ->
            cfg.dependencies.forEach { dep ->
                val artifact = "${dep.group}:${dep.name}"
                if (artifact.contains("spring-web") || artifact.contains("spring-boot-starter-web") || artifact.contains("jpa")) {
                    violations += "Boundary violation: 'hantolly-ledger' must not depend on '$artifact' (configuration '${cfg.name}')"
                }
            }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(violations.joinToString(separator = "\n"))
        }
    }
}

val verifySpdxHeaders = tasks.register("verifySpdxHeaders") {
    group = "verification"
    description = "Verifies every Kotlin and SQL source file has the expected SPDX-License-Identifier header."

    doLast {
        val violations = mutableListOf<String>()
        val sourceExts = setOf("kt", "kts", "sql")

        fun checkFile(file: File, expectedLicense: String) {
            val head = file.useLines { lines -> lines.take(5).toList() }
            val expectedLine = "SPDX-License-Identifier: $expectedLicense"
            if (head.none { it.contains(expectedLine) }) {
                violations += "Missing '$expectedLine' in ${file.relativeTo(rootDir)}"
            }
            if (head.none { it.contains("SPDX-FileCopyrightText:") }) {
                violations += "Missing 'SPDX-FileCopyrightText:' in ${file.relativeTo(rootDir)}"
            }
        }

        listOf(
            file("settings.gradle.kts"),
            file("build.gradle.kts"),
            file("gradle/libs.versions.toml"),
        ).forEach {
            if (it.exists()) checkFile(it, "AGPL-3.0-only")
        }

        subprojects.forEach { proj ->
            val expected = if (proj.name in apacheModules) "Apache-2.0" else "AGPL-3.0-only"
            proj.projectDir.walkTopDown()
                .onEnter { dir -> dir.name !in setOf("build", ".gradle", "bin", "out") }
                .filter { it.isFile && it.extension in sourceExts }
                .forEach { checkFile(it, expected) }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(violations.joinToString(separator = "\n"))
        }
    }
}

tasks.register("check") {
    group = "verification"
    dependsOn(verifyLicenseBoundary, verifySpdxHeaders)
    dependsOn(subprojects.map { it.tasks.named("check") })
}
