package org.pnx.beacon.proxy.session;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.data.actor.ActorLink;
import org.cloudburstmc.protocol.bedrock.data.ActorLinkType;
import org.cloudburstmc.protocol.bedrock.data.payload.move.PositionMode;
import org.cloudburstmc.protocol.bedrock.packet.AddActorPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetActorLinkPacket;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;
import org.junit.jupiter.api.Test;
import org.pnx.beacon.proxy.network.ProtocolCodecs;

import java.io.InputStream;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntityIdSwapTest {

    private static final BedrockCodec CODEC = new ProtocolCodecs(true).forProtocol(2193).orElseThrow().full();

    @Test
    void idsAreSwappedBothWays() {
        // The client knows itself as 1; the new server calls the player 7.
        EntityIdSwap swap = new EntityIdSwap(1, 1, 7, 7);
        MovePlayerPacket fromServer = new MovePlayerPacket();
        fromServer.setPlayerRuntimeID(7);
        fromServer.setRidingRuntimeID(42);
        assertTrue(swap.rewrite(fromServer));
        assertEquals(1, fromServer.getPlayerRuntimeID());
        assertEquals(42, fromServer.getRidingRuntimeID(), "other ids stay");

        // An entity of the new server that uses the client's id must not be taken for the player.
        AddActorPacket clash = new AddActorPacket();
        clash.setTargetActorID(1);
        clash.setTargetRuntimeID(1);
        assertTrue(swap.rewrite(clash));
        assertEquals(7, clash.getTargetRuntimeID());

        // Nested, immutable data: links between entities.
        SetActorLinkPacket link = new SetActorLinkPacket();
        link.setLink(new ActorLink(7, 99, ActorLinkType.RIDING, false, false));
        assertTrue(swap.rewrite(link));
        assertEquals(1, link.getLink().getTargetA());
        assertEquals(99, link.getLink().getTargetB());

        assertTrue(new EntityIdSwap(5, 5, 5, 5).isIdentity());
    }

    @Test
    void abilitiesWrittenAsPlainLongsAreSwapped() {
        // The player's abilities carry the unique id as a little-endian long, not a var-long.
        long serverUnique = Long.MIN_VALUE + 1;
        EntityIdSwap swap = new EntityIdSwap(1, 3, 7, serverUnique);
        org.cloudburstmc.protocol.bedrock.packet.UpdateAbilitiesPacket abilities =
                new org.cloudburstmc.protocol.bedrock.packet.UpdateAbilitiesPacket();
        abilities.getData().setTargetPlayerRawId(serverUnique);
        abilities.getData().setPlayerPermissions(org.cloudburstmc.protocol.bedrock.data.PlayerPermissionLevel.MEMBER);
        abilities.getData().setCommandPermissions(org.cloudburstmc.protocol.bedrock.data.command.CommandPermissionLevel.ANY);
        ByteBuf encoded = Unpooled.buffer();
        CODEC.tryEncode(CODEC.createHelper(), encoded, abilities);

        assertTrue(swap.mayContain(encoded));
        assertTrue(swap.rewrite(abilities));
        assertEquals(3, abilities.getData().getTargetPlayerRawId());
    }

    @Test
    void onlyPacketsWithEntityIdsAreConsidered() throws Exception {
        Set<Integer> affected = EntityIdSwap.affectedPackets(CODEC);
        assertTrue(affected.contains(CODEC.getPacketDefinition(MovePlayerPacket.class).getId()));
        assertTrue(affected.contains(CODEC.getPacketDefinition(AddActorPacket.class).getId()));
        assertTrue(affected.contains(CODEC.getPacketDefinition(SetActorLinkPacket.class).getId()));
        assertFalse(affected.contains(CODEC.getPacketDefinition(TextPacket.class).getId()));

        EntityIdSwap swap = new EntityIdSwap(1, 1, 300, 300);
        MovePlayerPacket move = new MovePlayerPacket();
        move.setPlayerRuntimeID(300);
        move.setPosition(Vector3f.ZERO);
        move.setRotation(Vector3f.ZERO);
        move.setPositionMode(PositionMode.NORMAL);
        assertTrue(swap.mayContain(encode(move)), "300 is in the bytes");
        move.setPlayerRuntimeID(12345);
        assertFalse(swap.mayContain(encode(move)), "nothing to swap: the packet is relayed untouched");
    }

    @Test
    void aRealPowerNukkitXStartGameSurvivesTheProxy() throws Exception {
        byte[] body;
        try (InputStream in = getClass().getResourceAsStream("/pnx-startgame-2193.bin")) {
            assertNotNull(in, "fixture captured from PowerNukkitX 3.0.5");
            body = in.readAllBytes();
        }
        int id = CODEC.getPacketDefinition(StartGamePacket.class).getId();
        StartGamePacket start = (StartGamePacket) CODEC.tryDecode(CODEC.createHelper(), Unpooled.wrappedBuffer(body), id,
                PacketRecipient.CLIENT);
        assertTrue(start.getRuntimeID() > 0);
        assertNotNull(start.getSettings().getSpawnSettings().getDimension());

        start.setRuntimeID(77);
        start.setEntityID(77);
        ByteBuf encoded = encode(start);
        StartGamePacket again = (StartGamePacket) CODEC.tryDecode(CODEC.createHelper(), encoded, id, PacketRecipient.CLIENT);
        assertEquals(77, again.getRuntimeID());
        assertEquals(start.getPosition(), again.getPosition());
        assertEquals(start.getSettings().getGameDifficulty(), again.getSettings().getGameDifficulty());
    }

    private static ByteBuf encode(BedrockPacket packet) throws Exception {
        ByteBuf buffer = Unpooled.buffer();
        CODEC.tryEncode(CODEC.createHelper(), buffer, packet);
        return buffer;
    }

    @Test
    void theByteScanFindsAnIdAtAnyPlaceAndInAnyBuffer() {
        EntityIdSwap swap = new EntityIdSwap(500_000, 500_000, 300_000, 300_000);
        byte[] id = EntityIdSwap.longLE(300_000);
        java.util.Random random = new java.util.Random(11);
        for (int length = 8; length < 64; length++) {
            for (int at = -1; at <= length - id.length; at++) {
                byte[] bytes = new byte[length];
                random.nextBytes(bytes);
                for (int k = 0; k < bytes.length; k++) {
                    bytes[k] = (byte) (bytes[k] & 0x0F); // never a pattern's first byte by chance
                }
                if (at >= 0) {
                    System.arraycopy(id, 0, bytes, at, id.length);
                }
                io.netty.buffer.ByteBuf heap = io.netty.buffer.Unpooled.buffer().writeBytes(new byte[]{9, 9}).writeBytes(bytes);
                heap.skipBytes(2);
                io.netty.buffer.ByteBuf direct = io.netty.buffer.Unpooled.directBuffer().writeBytes(bytes);
                assertEquals(at >= 0, swap.mayContain(heap), "heap, at " + at);
                assertEquals(at >= 0, swap.mayContain(direct), "direct, at " + at);
                assertEquals(2, heap.readerIndex(), "the reader index is not moved");
                heap.release();
                direct.release();
            }
        }
    }
}
