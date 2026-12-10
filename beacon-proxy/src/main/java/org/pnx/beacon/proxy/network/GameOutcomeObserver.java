package org.pnx.beacon.proxy.network;

import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import org.cloudburstmc.netty.signaling.ProviderClient;
import org.cloudburstmc.netty.signaling.admission.AdmissionPrincipal;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetLocalPlayerAsInitializedPacket;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntPredicate;

/**
 * Tells the NXS provider how each join it admitted ended: {@code JOINED} once the player spawned,
 * {@code REJECTED} when Beacon sent a disconnect first. The provider uses it to rate the route it
 * picked; nothing about the player (name, reason text) leaves the proxy.
 * <p>
 * One instance per channel, placed between the packet codec and the {@link BedrockConnection}. Only
 * channels the provider admitted carry an {@link AdmissionPrincipal}; on the others it does nothing.
 */
final class GameOutcomeObserver extends ChannelDuplexHandler {

    static final String NAME = "nxs-game-outcome";
    /** The id of DisconnectPacket on the wire; outbound wrappers carry the id but not the packet. */
    private static final int DISCONNECT_PACKET_ID = 0x05;

    /** Where outcomes go, normally {@link ProviderClient#reportGameOutcome}. */
    @FunctionalInterface
    interface Sink {
        /** @return false when the outcome was dropped */
        boolean report(String ticketId, ProviderClient.GameOutcome outcome, String reason);
    }

    private final Sink sink;
    private final IntPredicate supportedProtocol;
    private final AtomicLong dropped;
    private boolean unsupportedVersion;
    private boolean reported;

    GameOutcomeObserver(Sink sink, IntPredicate supportedProtocol, AtomicLong dropped) {
        this.sink = sink;
        this.supportedProtocol = supportedProtocol;
        this.dropped = dropped;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (!reported && msg instanceof BedrockPacketWrapper wrapper && isMainClient(wrapper)) {
            if (wrapper.getPacket() instanceof RequestNetworkSettingsPacket settings) {
                unsupportedVersion = !supportedProtocol.test(settings.getClientNetworkVersion());
            } else if (wrapper.getPacket() instanceof SetLocalPlayerAsInitializedPacket) {
                // The client sends this once it stands in the world of the server Beacon picked.
                report(ctx.channel(), true);
            }
        }
        ctx.fireChannelRead(msg);
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
        if (!reported && msg instanceof BedrockPacketWrapper wrapper && isMainClient(wrapper)
                && wrapper.getPacketId() == DISCONNECT_PACKET_ID) {
            report(ctx.channel(), false);
        }
        ctx.write(msg, promise);
    }

    private static boolean isMainClient(BedrockPacketWrapper wrapper) {
        return wrapper.getSenderSubClientId() == 0 && wrapper.getTargetSubClientId() == 0;
    }

    private void report(Channel channel, boolean joined) {
        AdmissionPrincipal principal = channel.attr(AdmissionPrincipal.KEY).get();
        if (principal == null) {
            return;
        }
        // Set before reporting: a dropped outcome must not turn a later disconnect into a rejection.
        reported = true;
        String reason = joined ? "play_ready" : unsupportedVersion ? "unsupported_version" : "server_rejected";
        boolean sent = sink.report(principal.ticketId(),
                joined ? ProviderClient.GameOutcome.JOINED : ProviderClient.GameOutcome.REJECTED, reason);
        if (!sent) {
            dropped.incrementAndGet();
        }
    }
}
