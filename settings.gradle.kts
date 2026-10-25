rootProject.name = "Beacon"

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://repo.powernukkitx.org/releases")
        maven("https://repo.opencollab.dev/maven-releases/")
        maven("https://repo.opencollab.dev/maven-snapshots/") {
            mavenContent { snapshotsOnly() }
        }
        maven("https://jitpack.io")
    }
}

include("beacon-forwarding", "beacon-api", "beacon-proxy", "beacon-pnx")
