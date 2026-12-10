package org.pnx.beacon.proxy.network;

import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.v1001.Bedrock_v1001;
import org.cloudburstmc.protocol.bedrock.codec.v2168.Bedrock_v2168;
import org.cloudburstmc.protocol.bedrock.codec.v2169.Bedrock_v2169;
import org.cloudburstmc.protocol.bedrock.codec.v2192.Bedrock_v2192;
import org.cloudburstmc.protocol.bedrock.codec.v2207.Bedrock_v2207;
import org.cloudburstmc.protocol.bedrock.codec.v2225.Bedrock_v2225;
import org.cloudburstmc.protocol.bedrock.codec.v2259.Bedrock_v2259;
import org.cloudburstmc.protocol.bedrock.codec.v818.Bedrock_v818;
import org.cloudburstmc.protocol.bedrock.codec.v819.Bedrock_v819;
import org.cloudburstmc.protocol.bedrock.codec.v827.Bedrock_v827;
import org.cloudburstmc.protocol.bedrock.codec.v844.Bedrock_v844;
import org.cloudburstmc.protocol.bedrock.codec.v859.Bedrock_v859;
import org.cloudburstmc.protocol.bedrock.codec.v898.Bedrock_v898;
import org.cloudburstmc.protocol.bedrock.codec.v924.Bedrock_v924;
import org.cloudburstmc.protocol.bedrock.codec.v944.Bedrock_v944;
import org.cloudburstmc.protocol.bedrock.codec.v975.Bedrock_v975;
import org.cloudburstmc.protocol.bedrock.packet.ClientToServerHandshakePacket;
import org.cloudburstmc.protocol.bedrock.packet.CommandRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.DisconnectPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayStatusPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.ServerToClientHandshakePacket;
import org.cloudburstmc.protocol.bedrock.packet.SetLocalPlayerAsInitializedPacket;
import org.cloudburstmc.protocol.bedrock.packet.TransferPacket;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Protocol versions Beacon accepts, and the codecs it uses for each.
 * <p>
 * Beacon only decodes the handful of packets it acts on. Every other packet stays an opaque buffer that
 * is relayed byte for byte, which keeps the proxy fast and means a game update rarely breaks it: only the
 * layout of those few packets matters, not the hundreds of gameplay packets.
 */
public final class ProtocolCodecs {

    /** Codecs bundled with the protocol library, newest first. */
    private static final List<BedrockCodec> KNOWN = List.of(
            Bedrock_v2259.CODEC, Bedrock_v2225.CODEC, Bedrock_v2207.CODEC, Bedrock_v2192.CODEC, Bedrock_v2169.CODEC,
            Bedrock_v2168.CODEC, Bedrock_v1001.CODEC, Bedrock_v975.CODEC, Bedrock_v944.CODEC,
            Bedrock_v924.CODEC, Bedrock_v898.CODEC, Bedrock_v859.CODEC, Bedrock_v844.CODEC,
            Bedrock_v827.CODEC, Bedrock_v819.CODEC, Bedrock_v818.CODEC);

    /**
     * Codecs for one protocol version.
     *
     * @param full           every packet, used to encode packets the proxy writes itself
     * @param playerInbound  packets Beacon decodes from players
     * @param backendInbound packets Beacon decodes from backend servers
     * @param exact          whether the version is one the library knows, rather than borrowed from the
     *                       closest older version
     */
    public record Codecs(BedrockCodec full, BedrockCodec playerInbound, BedrockCodec backendInbound, boolean exact) {

        public int protocolVersion() {
            return full.getProtocolVersion();
        }

        public String minecraftVersion() {
            return full.getMinecraftVersion();
        }

        public int raknetVersion() {
            return full.getRaknetProtocolVersion();
        }
    }

    private final boolean acceptUnknown;
    private final ConcurrentMap<Integer, Codecs> cache = new ConcurrentHashMap<>();

    /**
     * @param acceptUnknown accept versions the library does not know by reusing the codec of the closest
     *                      older known version
     */
    public ProtocolCodecs(boolean acceptUnknown) {
        this.acceptUnknown = acceptUnknown;
    }

    public Optional<Codecs> forProtocol(int protocol) {
        Codecs cached = cache.get(protocol);
        if (cached != null) {
            return Optional.of(cached);
        }
        for (BedrockCodec codec : KNOWN) {
            if (codec.getProtocolVersion() == protocol) {
                return Optional.of(cache.computeIfAbsent(protocol, p -> create(codec, true)));
            }
        }
        if (!acceptUnknown || protocol < oldest().getProtocolVersion()) {
            return Optional.empty();
        }
        BedrockCodec base = KNOWN.stream()
                .filter(codec -> codec.getProtocolVersion() < protocol)
                .max(Comparator.comparingInt(BedrockCodec::getProtocolVersion))
                .orElseThrow();
        return Optional.of(cache.computeIfAbsent(protocol,
                p -> create(base.toBuilder().protocolVersion(p).build(), false)));
    }

    public boolean isTooOld(int protocol) {
        return protocol < oldest().getProtocolVersion();
    }

    public BedrockCodec latest() {
        return KNOWN.getFirst();
    }

    public BedrockCodec oldest() {
        return KNOWN.getLast();
    }

    /** Every protocol version with a codec of its own, oldest first. */
    public java.util.List<Integer> protocolVersions() {
        return KNOWN.stream().map(BedrockCodec::getProtocolVersion).distinct().sorted().toList();
    }

    public int[] raknetVersions() {
        return KNOWN.stream().mapToInt(BedrockCodec::getRaknetProtocolVersion).distinct().toArray();
    }

    @SuppressWarnings("unchecked")
    private static Codecs create(BedrockCodec full, boolean exact) {
        BedrockCodec playerInbound = full.toBuilder().retainPackets(
                RequestNetworkSettingsPacket.class,
                LoginPacket.class,
                ClientToServerHandshakePacket.class,
                CommandRequestPacket.class,
                SetLocalPlayerAsInitializedPacket.class
        ).build();
        BedrockCodec backendInbound = full.toBuilder().retainPackets(
                NetworkSettingsPacket.class,
                PlayStatusPacket.class,
                ServerToClientHandshakePacket.class,
                DisconnectPacket.class,
                TransferPacket.class
        ).build();
        return new Codecs(full, playerInbound, backendInbound, exact);
    }
}
