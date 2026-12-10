// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: AGPL-3.0-only

import org.springframework.boot.gradle.plugin.SpringBootPlugin

dependencyManagement {
    imports {
        mavenBom(SpringBootPlugin.BOM_COORDINATES)
    }
}

dependencies {
    implementation(project(":hantolly-ledger"))
    implementation(project(":hantolly-metering"))
    implementation(project(":hantolly-sdk"))
    implementation(libs.spring.jdbc)

    testImplementation(project(":hantolly-api"))
    testImplementation(libs.spring.boot.starter.jdbc.test)
    testImplementation(libs.spring.boot.testcontainers)
    testImplementation(libs.flyway.core)
    testImplementation(libs.flyway.database.postgresql)
    testImplementation(libs.hikaricp)
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.postgresql)
}
