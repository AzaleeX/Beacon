plugins {
    java
    alias(libs.plugins.shadow) apply false
}

// The version lives in gradle.properties. A release build (-Prelease) uses it as is; a CI build may add
// a pre-release suffix (-PversionSuffix=dev.12+abc1234); anything else is a SNAPSHOT of it.
val baseVersion = providers.gradleProperty("beaconVersion").get()
val versionSuffix = providers.gradleProperty("versionSuffix").orNull
val beaconVersion = when {
    providers.gradleProperty("release").isPresent -> baseVersion
    !versionSuffix.isNullOrBlank() -> "$baseVersion-$versionSuffix"
    else -> "$baseVersion-SNAPSHOT"
}

allprojects {
    group = "org.pnx.beacon"
    version = beaconVersion
}

subprojects {
    apply(plugin = "java")

    java {
        toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(25)
        options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Xlint:unchecked"))
    }

    dependencies {
        "testImplementation"(platform(rootProject.libs.junit.bom))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}
