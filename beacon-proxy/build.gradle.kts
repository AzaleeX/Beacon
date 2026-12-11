import org.apache.logging.log4j.core.config.plugins.processor.PluginCache
import java.net.URI
import java.util.Collections
import java.util.zip.ZipFile

buildscript {
    dependencies {
        classpath(libs.log4j.core)
    }
}

plugins {
    application
    alias(libs.plugins.shadow)
}

dependencies {
    implementation(project(":beacon-api"))
    implementation(project(":beacon-forwarding"))

    // RakNet asks for Netty 4.1 modules; mixing them with 4.2 breaks at run time (NoSuchMethodError).
    implementation(platform(libs.netty.bom))
    implementation(libs.bedrock.connection)
    implementation(libs.raknet)
    implementation(libs.nethernet)
    // NXS: an external signaling provider finds players and hands their connections to this proxy.
    implementation(libs.netty.external.signaling)
    implementation(libs.libdatachannel)
    implementation(libs.netty.handler)
    implementation(libs.netty.codec.http)
    implementation(variantOf(libs.netty.epoll) { classifier("linux-x86_64") })
    implementation(variantOf(libs.netty.epoll) { classifier("linux-aarch_64") })
    implementation(variantOf(libs.netty.kqueue) { classifier("osx-x86_64") })
    implementation(variantOf(libs.netty.kqueue) { classifier("osx-aarch_64") })
    implementation(libs.jose4j)
    implementation(libs.snakeyaml)
    implementation(libs.gson)

    // Optional storage: accounts and bans in SQLite or MySQL, chosen in config.yml. Drivers are only
    // wanted at runtime, and never without the feature on.
    runtimeOnly(libs.sqlite.jdbc)
    runtimeOnly(libs.mysql.connector)

    implementation(libs.log4j.api)
    implementation(libs.log4j.core)
    implementation(libs.log4j.slf4j)
    implementation(libs.tca)
    implementation(libs.jline.reader)
    implementation(libs.jline.terminal.jni)
}

application {
    mainClass.set("org.pnx.beacon.proxy.BeaconLauncher")
}

tasks.jar {
    manifest {
        attributes(
            "Implementation-Title" to "Beacon",
            "Implementation-Version" to project.version,
            "Multi-Release" to "true",
        )
    }
}

// log4j-core and TerminalConsoleAppender each ship a Log4j2Plugins.dat. In a single jar only one can
// survive, and losing log4j-core's silently removes every appender. Merge them into our own resources,
// which the shadow jar takes before any dependency's copy.
val log4jPluginCache = "META-INF/org/apache/logging/log4j/core/config/plugins/Log4j2Plugins.dat"
val mergeLog4jPlugins by tasks.registering {
    val runtime = configurations.runtimeClasspath
    val output = layout.buildDirectory.dir("generated/log4j-plugins")
    inputs.files(runtime)
    outputs.dir(output)
    doLast {
        val sources = runtime.get().files.filter { file ->
            file.name.endsWith(".jar") && ZipFile(file).use { it.getEntry(log4jPluginCache) != null }
        }.map { URI.create("jar:" + it.toURI() + "!/" + log4jPluginCache).toURL() }
        val cache = PluginCache()
        cache.loadCacheFiles(Collections.enumeration(sources))
        val target = output.get().file(log4jPluginCache).asFile
        target.parentFile.mkdirs()
        target.outputStream().use { cache.writeCache(it) }
    }
}

sourceSets.main {
    resources.srcDir(mergeLog4jPlugins)
}

tasks.shadowJar {
    archiveBaseName.set("Beacon")
    archiveClassifier.set("")
    archiveVersion.set("")
    mergeServiceFiles()
    manifest {
        attributes(
            "Main-Class" to "org.pnx.beacon.proxy.BeaconLauncher",
            "Implementation-Title" to "Beacon",
            "Implementation-Version" to project.version,
            "Built-For-PowerNukkitX" to libs.versions.powernukkitx.get().removeSuffix("-SNAPSHOT"),
            "Multi-Release" to "true",
            "Enable-Native-Access" to "ALL-UNNAMED",
        )
    }
}

tasks.build {
    dependsOn(tasks.shadowJar)
}

tasks.named<JavaExec>("run") {
    workingDir = layout.projectDirectory.dir("run").asFile.also { it.mkdirs() }
    standardInput = System.`in`
}
