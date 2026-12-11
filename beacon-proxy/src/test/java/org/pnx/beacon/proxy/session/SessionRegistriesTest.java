package org.pnx.beacon.proxy.session;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;
import org.cloudburstmc.protocol.bedrock.packet.TrimDataPacket;
import org.junit.jupiter.api.Test;
import org.pnx.beacon.proxy.network.ProtocolCodecs;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SessionRegistriesTest {

    private final BedrockCodec codec = new ProtocolCodecs(true).forProtocol(2259).orElseThrow().full();

    private static ByteBuf body(String content) {
        return Unpooled.copiedBuffer(content, StandardCharsets.UTF_8);
    }

    @Test
    void theSameRegistryTwiceIsDroppedADifferentOneGoesThrough() {
        SessionRegistries registries = new SessionRegistries(codec);
        int trims = codec.getPacketDefinition(TrimDataPacket.class).getId();

        assertEquals(SessionRegistries.Verdict.FORWARD, registries.check(trims, body("trims of server A")));
        ByteBuf again = body("trims of server A");
        assertEquals(SessionRegistries.Verdict.DUPLICATE, registries.check(trims, again));
        assertEquals(0, again.readerIndex(), "the payload is only read");
        assertEquals(SessionRegistries.Verdict.CHANGED, registries.check(trims, body("other trims")));
    }

    @Test
    void ordinaryPacketsAreNeverHeldBack() {
        SessionRegistries registries = new SessionRegistries(codec);
        int text = codec.getPacketDefinition(TextPacket.class).getId();
        assertEquals(SessionRegistries.Verdict.FORWARD, registries.check(text, body("hi")));
        assertEquals(SessionRegistries.Verdict.FORWARD, registries.check(text, body("hi")));
    }
}
