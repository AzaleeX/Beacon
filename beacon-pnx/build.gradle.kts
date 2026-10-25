plugins {
    alias(libs.plugins.shadow)
}

dependencies {
    compileOnly(libs.powernukkitx)
    implementation(project(":beacon-forwarding"))
}

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("plugin.yml") {
        expand("version" to version)
    }
}

tasks.shadowJar {
    archiveBaseName.set("Beacon-PNX")
    archiveClassifier.set("")
    archiveVersion.set("")
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
