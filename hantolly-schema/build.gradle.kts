import org.flywaydb.core.Flyway
import org.jooq.codegen.GenerationTool
import org.jooq.meta.jaxb.Configuration
import org.jooq.meta.jaxb.Database
import org.jooq.meta.jaxb.Generate
import org.jooq.meta.jaxb.Generator
import org.jooq.meta.jaxb.Jdbc
import org.jooq.meta.jaxb.Target
import org.springframework.boot.gradle.plugin.SpringBootPlugin
import org.testcontainers.postgresql.PostgreSQLContainer

// Owns the database schema: Flyway migrations (src/main/resources/db/migration) and the jOOQ classes
// generated from them. The migrations are applied to a throwaway PostgreSQL container and jOOQ reads the
// real catalog, so PL/pgSQL triggers and DO blocks need no special parsing (ADR-0009). Needs Docker,
// like the integration tests; the task is up to date until a migration changes.
buildscript {
    dependencies {
        classpath(libs.jooq.codegen)
        classpath(libs.codegen.flyway.core)
        classpath(libs.codegen.flyway.database.postgresql)
        classpath(libs.codegen.postgresql)
        classpath(libs.codegen.testcontainers.postgresql)
    }
}

plugins {
    `java-library`
}

dependencyManagement {
    imports {
        mavenBom(SpringBootPlugin.BOM_COORDINATES)
    }
}

dependencies {
    api(libs.jooq)
}

val migrationDir = layout.projectDirectory.dir("src/main/resources/db/migration")
val jooqOutputDir = layout.buildDirectory.dir("generated-src/jooq")

val generateJooq =
    tasks.register("generateJooq") {
        group = "build"
        description = "Applies the Flyway migrations to a PostgreSQL container and generates jOOQ classes from it."
        inputs.dir(migrationDir).withPathSensitivity(PathSensitivity.RELATIVE)
        outputs.dir(jooqOutputDir)
        outputs.cacheIf { true }

        doLast {
            val outputDir = jooqOutputDir.get().asFile
            outputDir.deleteRecursively()
            PostgreSQLContainer("postgres:18-alpine").use { postgres ->
                postgres.start()
                Flyway
                    .configure()
                    .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                    .locations("filesystem:${migrationDir.asFile.absolutePath}")
                    .load()
                    .migrate()
                GenerationTool.generate(
                    Configuration()
                        .withJdbc(
                            Jdbc()
                                .withDriver("org.postgresql.Driver")
                                .withUrl(postgres.jdbcUrl)
                                .withUser(postgres.username)
                                .withPassword(postgres.password),
                        ).withGenerator(
                            Generator()
                                .withName("org.jooq.codegen.KotlinGenerator")
                                .withDatabase(
                                    Database()
                                        .withName("org.jooq.meta.postgres.PostgresDatabase")
                                        .withInputSchema("public")
                                        .withExcludes("flyway_schema_history"),
                                ).withGenerate(
                                    Generate()
                                        .withRecords(true)
                                        .withPojos(false)
                                        .withDaos(false)
                                        .withRoutines(false)
                                        // NOT NULL columns without a default become non-null record properties
                                        .withKotlinNotNullRecordAttributes(true),
                                ).withTarget(
                                    Target()
                                        .withPackageName("com.hantolly.schema.jooq")
                                        .withDirectory(outputDir.absolutePath),
                                ),
                        ),
                )
            }
        }
    }

kotlin {
    sourceSets.named("main") {
        kotlin.srcDir(jooqOutputDir)
    }
}

tasks.named("compileKotlin") {
    dependsOn(generateJooq)
}
