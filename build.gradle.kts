// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: AGPL-3.0-only

import org.gradle.api.artifacts.ProjectDependency
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    kotlin("jvm") version "2.3.21" apply false
    kotlin("plugin.spring") version "2.3.21" apply false
    id("org.springframework.boot") version "4.1.3" apply false
    id("io.spring.dependency-management") version "1.1.7" apply false
}

val apacheModules = setOf("hantolly-api-model", "hantolly-sdk")
val agplModules = setOf("hantolly-ledger", "hantolly-metering", "hantolly-api", "hantolly-proof")

allprojects {
    group = "com.hantolly"
    version = "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "io.spring.dependency-management")

    val isSdkModule = name in apacheModules

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(25))
        }
    }

    tasks.withType<JavaCompile> {
        options.release.set(if (isSdkModule) 17 else 25)
    }

    extensions.configure<KotlinJvmProjectExtension> {
        compilerOptions {
            jvmTarget.set(if (isSdkModule) JvmTarget.JVM_17 else JvmTarget.JVM_25)
            freeCompilerArgs.addAll(
                "-Xjsr305=strict",
                "-Xannotation-default-target=param-property",
                if (isSdkModule) "-Xjdk-release=17" else "-Xjdk-release=25",
            )
        }
    }

    dependencies {
        add("testImplementation", kotlin("test-junit5"))
        add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher")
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
        }

        listOf(file("settings.gradle.kts"), file("build.gradle.kts")).forEach {
            if (it.exists()) checkFile(it, "AGPL-3.0-only")
        }

        subprojects.forEach { proj ->
            val expected = if (proj.name in apacheModules) "Apache-2.0" else "AGPL-3.0-only"
            proj.projectDir.walkTopDown()
                .onEnter { dir -> dir.name !in setOf("build", ".gradle") }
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
