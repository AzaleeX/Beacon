package org.pnx.beacon.proxy.network;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;
import org.cloudburstmc.protocol.bedrock.BedrockPong;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Keeps the server-list entry (MOTD, player count) that RakNet answers pings with up to date.
 */
public final class PingAdvertiser {

    private final long serverId = ThreadLocalRandom.current().nextLong();
    private final BedrockCodec codec;
    private String lastAdvertised;

    public PingAdvertiser(BedrockCodec codec) {
        this.codec = codec;
    }

    /** Builds the advertisement; returns null when it did not change since the last call. */
    public synchronized ByteBuf build(String motd, String subMotd, int onlinePlayers, int maxPlayers, int port) {
        BedrockPong pong = new BedrockPong()
                .edition("MCPE")
                .motd(clean(fill(motd, onlinePlayers, maxPlayers)))
                .subMotd(clean(fill(subMotd, onlinePlayers, maxPlayers)))
                .playerCount(onlinePlayers)
                .maximumPlayerCount(maxPlayers)
                .gameType("Survival")
                .nintendoLimited(false)
                .protocolVersion(codec.getProtocolVersion())
                .version(codec.getMinecraftVersion())
                .serverId(serverId)
                .ipv4Port(port)
                .ipv6Port(port);
        String key = pong.toString();
        if (Objects.equals(key, lastAdvertised)) {
            return null;
        }
        lastAdvertised = key;
        return pong.toByteBuf();
    }

    /** Builds the advertisement even when it did not change. */
    public synchronized ByteBuf forceBuild(String motd, String subMotd, int onlinePlayers, int maxPlayers, int port) {
        lastAdvertised = null;
        return build(motd, subMotd, onlinePlayers, maxPlayers, port);
    }

    /** MOTD placeholders: {online}, {max} and {version}. */
    String fill(String text, int onlinePlayers, int maxPlayers) {
        return text.replace("{online}", Integer.toString(onlinePlayers))
                .replace("{max}", Integer.toString(maxPlayers))
                .replace("{version}", codec.getMinecraftVersion());
    }

    public void apply(List<Channel> serverChannels, ByteBuf advertisement) {
        try {
            for (Channel channel : serverChannels) {
                channel.config().setOption(RakChannelOption.RAK_ADVERTISEMENT, advertisement.retainedSlice());
            }
        } finally {
            advertisement.release();
        }
    }

    /** The advertisement is ';'-separated: a ';' inside the MOTD would shift every field after it. */
    private static String clean(String text) {
        return text.replace(';', ' ');
    }
}
