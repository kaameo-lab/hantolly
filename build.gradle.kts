import org.gradle.api.artifacts.ProjectDependency
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.spring.dependency.management) apply false
    alias(libs.plugins.spotless)
}

val apacheModules = setOf("hantolly-api-model", "hantolly-sdk")
val apacheExtraPaths = setOf("sdk-typescript", "examples")
val agplModules = setOf("hantolly-core", "hantolly-schema", "hantolly-ledger", "hantolly-metering", "hantolly-api", "hantolly-proof")

val serverJavaVersion =
    libs.versions.java.server
        .get()
        .toInt()
val sdkJavaVersion =
    libs.versions.java.sdk
        .get()
        .toInt()
val kotlinJvmPluginId =
    libs.plugins.kotlin.jvm
        .get()
        .pluginId
val depMgmtPluginId =
    libs.plugins.spring.dependency.management
        .get()
        .pluginId
val junitLauncher = libs.junit.platform.launcher

allprojects {
    group = "com.hantolly"
    version = "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}

subprojects {
    pluginManager.apply(kotlinJvmPluginId)
    pluginManager.apply(depMgmtPluginId)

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

val verifyLicenseBoundary =
    tasks.register("verifyLicenseBoundary") {
        group = "verification"
        description =
            "Verifies Apache-2.0 modules never depend on AGPL-3.0 modules, hantolly-ledger stays web-free, hantolly-core stays dependency-free, and hantolly-metering never depends on hantolly-ledger."

        doLast {
            val violations = mutableListOf<String>()

            subprojects.filter { it.name in apacheModules }.forEach { proj ->
                proj.configurations.forEach { cfg ->
                    cfg.dependencies.withType(ProjectDependency::class.java).forEach { dep ->
                        if (dep.name in agplModules) {
                            violations +=
                                "License violation: Apache-2.0 module '${proj.name}' depends on AGPL-3.0 module '${dep.name}' (configuration '${cfg.name}')"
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

            project(":hantolly-core").configurations.forEach { cfg ->
                cfg.dependencies.forEach { dep ->
                    if (dep is ProjectDependency || dep.group == "org.springframework" ||
                        dep.group?.startsWith("org.springframework.") == true
                    ) {
                        violations +=
                            "Boundary violation: 'hantolly-core' must stay free of module and Spring dependencies, found '${dep.group}:${dep.name}' (configuration '${cfg.name}')"
                    }
                }
            }

            project(":hantolly-metering").configurations.forEach { cfg ->
                cfg.dependencies.withType(ProjectDependency::class.java).forEach { dep ->
                    if (dep.name == "hantolly-ledger") {
                        violations +=
                            "Boundary violation: 'hantolly-metering' must not depend on optional module 'hantolly-ledger' (configuration '${cfg.name}')"
                    }
                }
            }

            if (violations.isNotEmpty()) {
                throw GradleException(violations.joinToString(separator = "\n"))
            }
        }
    }

val verifyReuseMetadata =
    tasks.register("verifyReuseMetadata") {
        group = "verification"
        description = "Verifies REUSE.toml, NOTICE, and license texts cover every Apache-2.0 and AGPL-3.0 module."

        doLast {
            val missing = mutableListOf<String>()
            listOf(
                "REUSE.toml",
                "LICENSE",
                "NOTICE",
                "LICENSES/AGPL-3.0-only.txt",
                "LICENSES/Apache-2.0.txt",
            ).forEach { rel ->
                if (!file(rel).isFile) missing += "Missing required licensing file: $rel"
            }

            val reuseText = if (file("REUSE.toml").isFile) file("REUSE.toml").readText() else ""
            (apacheModules + apacheExtraPaths).forEach { mod ->
                if (!file("$mod/LICENSE").isFile) missing += "Missing Apache-2.0 LICENSE in $mod/"
                if (!reuseText.contains("\"$mod/**\"")) missing += "REUSE.toml does not declare Apache-2.0 path for $mod"
            }

            if (missing.isNotEmpty()) {
                throw GradleException(missing.joinToString(separator = "\n"))
            }
        }
    }

spotless {
    kotlin {
        target("*/src/**/*.kt")
        targetExclude("**/build/**", "**/bin/**", "**/out/**")
        ktlint(libs.versions.ktlint.get())
    }
    kotlinGradle {
        target("*.gradle.kts", "*/*.gradle.kts")
        targetExclude("**/build/**", "**/bin/**", "**/out/**")
        ktlint(libs.versions.ktlint.get())
    }
}

tasks.named("check") {
    dependsOn(verifyLicenseBoundary, verifyReuseMetadata)
    dependsOn(subprojects.map { it.tasks.named("check") })
}
