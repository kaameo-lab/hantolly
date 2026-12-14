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
    api(project(":hantolly-schema"))
    implementation(libs.spring.tx)
    implementation(libs.jackson.module.kotlin)
}
