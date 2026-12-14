plugins {
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
}

dependencies {
    implementation(project(":hantolly-api-model"))
    implementation(project(":hantolly-core"))
    implementation(project(":hantolly-schema"))
    implementation(project(":hantolly-ledger"))
    implementation(project(":hantolly-metering"))

    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.jooq)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.flyway.database.postgresql)
    implementation(libs.kotlin.reflect)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.springdoc.openapi.starter.webmvc.ui)

    runtimeOnly(libs.postgresql)

    // Local runs only (never packaged): bootRun starts ../compose.yml's Postgres and wires the datasource to it,
    // and DevTools restarts the app when classes change.
    developmentOnly(libs.spring.boot.docker.compose)
    developmentOnly(libs.spring.boot.devtools)

    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.jdbc.test)
    testImplementation(libs.spring.boot.starter.flyway.test)
    testImplementation(libs.spring.boot.testcontainers)
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.postgresql)
}

// Run from the repo root like the IDE does, so Docker Compose support finds ./compose.yml in both cases.
tasks.bootRun {
    workingDir = rootProject.projectDir
}
