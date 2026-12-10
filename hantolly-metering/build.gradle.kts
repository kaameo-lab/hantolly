// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: AGPL-3.0-only

import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    `java-library`
}

dependencyManagement {
    imports {
        mavenBom(SpringBootPlugin.BOM_COORDINATES)
    }
}

dependencies {
    api(project(":hantolly-ledger"))
    implementation("org.springframework:spring-jdbc")
    implementation("org.springframework:spring-tx")
}
