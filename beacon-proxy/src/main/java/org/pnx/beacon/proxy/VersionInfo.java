package org.pnx.beacon.proxy;

import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.pnx.beacon.proxy.network.ProtocolCodecs;

import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.stream.Collectors;

/**
 * What this build of Beacon is and speaks, for {@code java -jar Beacon.jar --version}. The release
 * workflow reads the {@code --json} form to write the compatibility table of the release notes, so the
 * notes can never disagree with the jar they ship.
 *
 * @param version      Beacon's version, {@code dev} outside a built jar
 * @param oldest       oldest Bedrock version accepted
 * @param latest       newest Bedrock version accepted
 * @param protocols    every protocol number accepted, oldest first
 * @param powerNukkitX the PowerNukkitX version this build targets, or null when unknown
 * @param java         the Java feature version Beacon is compiled for
 */
public record VersionInfo(String version, String oldest, String latest, List<Integer> protocols,
                          String powerNukkitX, int java) {

    /** The Java release Beacon is compiled for; keep in step with build.gradle.kts. */
    private static final int JAVA_RELEASE = 25;

    public static VersionInfo current() {
        ProtocolCodecs codecs = new ProtocolCodecs(false);
        BedrockCodec oldest = codecs.oldest();
        BedrockCodec latest = codecs.latest();
        String version = BeaconProxy.class.getPackage().getImplementationVersion();
        return new VersionInfo(version == null ? "dev" : version, oldest.getMinecraftVersion(),
                latest.getMinecraftVersion(), codecs.protocolVersions(), manifestValue("Built-For-PowerNukkitX"),
                JAVA_RELEASE);
    }

    private static String manifestValue(String name) {
        try (var in = VersionInfo.class.getResourceAsStream("/META-INF/MANIFEST.MF")) {
            if (in == null) {
                return null;
            }
            Attributes attributes = new Manifest(in).getMainAttributes();
            return attributes.getValue(name);
        } catch (Exception e) {
            return null;
        }
    }

    public String text() {
        return "Beacon " + version + "\n"
                + "Bedrock " + oldest + " - " + latest + " (protocols " + protocols.getFirst() + " - "
                + protocols.getLast() + ")\n"
                + "PowerNukkitX " + (powerNukkitX == null ? "unknown" : powerNukkitX) + "\n"
                + "Java " + java + "+";
    }

    public String json() {
        return "{\"version\":" + quote(version)
                + ",\"bedrock\":{\"oldest\":" + quote(oldest) + ",\"latest\":" + quote(latest)
                + ",\"protocols\":[" + protocols.stream().map(String::valueOf).collect(Collectors.joining(",")) + "]}"
                + ",\"powernukkitx\":" + (powerNukkitX == null ? "null" : quote(powerNukkitX))
                + ",\"java\":" + java + "}";
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
