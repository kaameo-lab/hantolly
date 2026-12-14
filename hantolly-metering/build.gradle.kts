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
    api(project(":hantolly-core"))
    implementation(libs.spring.jdbc)
    implementation(libs.spring.tx)
    implementation(libs.jackson.module.kotlin)
}
