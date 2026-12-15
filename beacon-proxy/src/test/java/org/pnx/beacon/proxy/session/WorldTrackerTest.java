package org.pnx.beacon.proxy.session;

import org.cloudburstmc.protocol.bedrock.data.LevelEvent;
import org.cloudburstmc.protocol.bedrock.data.payload.boss.BossEventUpdateType;
import org.cloudburstmc.protocol.bedrock.data.payload.list.PlayerListAddEntry;
import org.cloudburstmc.protocol.bedrock.data.payload.list.PlayerListRemoveEntry;
import org.cloudburstmc.protocol.bedrock.packet.AddActorPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.BossEventPacket;
import org.cloudburstmc.protocol.bedrock.packet.LevelEventPacket;
import org.cloudburstmc.protocol.bedrock.packet.MobEffectPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerListPacket;
import org.cloudburstmc.protocol.bedrock.packet.RemoveActorPacket;
import org.cloudburstmc.protocol.bedrock.packet.RemoveObjectivePacket;
import org.cloudburstmc.protocol.bedrock.packet.SetDisplayObjectivePacket;
import org.junit.jupiter.api.Test;
import org.cloudburstmc.protocol.bedrock.packet.SetTitlePacket;
import org.cloudburstmc.protocol.bedrock.packet.ClientboundCloseFormPacket;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldTrackerTest {

    @Test
    void listsBarsAndObjectivesNeverPileUp() {
        WorldTracker tracker = new WorldTracker();
        PlayerListPacket list = new PlayerListPacket();
        for (int i = 0; i < WorldTracker.MAX_LISTED + 100; i++) {
            PlayerListAddEntry entry = new PlayerListAddEntry();
            entry.setUuid(new UUID(0, i));
            list.getEntries().add(entry);
        }
        tracker.observe(list);
        for (int i = 0; i < WorldTracker.MAX_BOSS_BARS + 100; i++) {
            BossEventPacket boss = new BossEventPacket();
            boss.setTargetActorID(i);
            boss.setEventType(BossEventUpdateType.ADD);
            tracker.observe(boss);
        }
        for (int i = 0; i < WorldTracker.MAX_OBJECTIVES + 100; i++) {
            SetDisplayObjectivePacket display = new SetDisplayObjectivePacket();
            display.setObjectiveName("objective" + i);
            tracker.observe(display);
        }
        int[] sizes = tracker.sizes();
        assertEquals(WorldTracker.MAX_LISTED, sizes[1]);
        assertEquals(WorldTracker.MAX_BOSS_BARS, sizes[2]);
        assertEquals(WorldTracker.MAX_OBJECTIVES, sizes[3]);
    }

    @Test
    void screenStateIsResetOnlyWhenTheServerUsedItAndOnlyOnce() {
        WorldTracker tracker = new WorldTracker();
        assertTrue(tracker.clear().stream().noneMatch(packet -> packet instanceof SetTitlePacket
                || packet instanceof ClientboundCloseFormPacket), "nothing used, nothing reset");
        tracker.used(WorldTracker.Leftover.TITLE);
        tracker.used(WorldTracker.Leftover.TITLE);
        tracker.used(WorldTracker.Leftover.FORM);
        List<BedrockPacket> first = tracker.clear();
        assertEquals(1, first.stream().filter(packet -> packet instanceof SetTitlePacket title
                && title.getTitleType() == SetTitlePacket.TitleType.CLEAR).count());
        assertEquals(1, first.stream().filter(ClientboundCloseFormPacket.class::isInstance).count());
        assertTrue(tracker.clear().stream().noneMatch(SetTitlePacket.class::isInstance), "forgotten once reset");
    }

    @Test
    void entitiesNeverPileUp() {
        WorldTracker tracker = new WorldTracker();
        tracker.clientUniqueId = 1;
        for (int i = 0; i < WorldTracker.MAX_ENTITIES + 500; i++) {
            tracker.observe(addActor(100 + i));
        }
        long removals = tracker.clear().stream().filter(RemoveActorPacket.class::isInstance).count();
        assertEquals(WorldTracker.MAX_ENTITIES, removals, "capped, the oldest forgotten");

        tracker.observe(addActor(5));
        org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket change =
                new org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket();
        change.setDimension(org.cloudburstmc.protocol.bedrock.data.payload.common.DimensionType.from(1));
        change.setPosition(org.cloudburstmc.math.vector.Vector3f.ZERO);
        tracker.observe(change);
        tracker.observe(addActor(6));
        List<Long> removed = tracker.clear().stream().filter(RemoveActorPacket.class::isInstance)
                .map(packet -> ((RemoveActorPacket) packet).getTargetActorID()).toList();
        assertEquals(List.of(6L), removed, "the client dropped the old dimension's entities itself");
    }

    @Test
    void clearTakesTheOldServersThingsOffTheScreen() {
        WorldTracker tracker = new WorldTracker();
        tracker.clientRuntimeId = 1;
        tracker.clientUniqueId = 1;

        tracker.observe(addActor(1)); // the player itself: never removed
        tracker.observe(addActor(7));
        tracker.observe(addActor(8));
        RemoveActorPacket gone = new RemoveActorPacket();
        gone.setTargetActorID(8);
        tracker.observe(gone);

        UUID listed = UUID.randomUUID();
        PlayerListPacket list = new PlayerListPacket();
        PlayerListAddEntry add = new PlayerListAddEntry();
        add.setUuid(listed);
        list.getEntries().add(add);
        tracker.observe(list);

        BossEventPacket boss = new BossEventPacket();
        boss.setTargetActorID(42);
        boss.setEventType(BossEventUpdateType.ADD);
        tracker.observe(boss);

        SetDisplayObjectivePacket objective = new SetDisplayObjectivePacket();
        objective.setObjectiveName("sidebar");
        tracker.observe(objective);

        MobEffectPacket effect = new MobEffectPacket();
        effect.setTargetRuntimeID(1);
        effect.setEvent(MobEffectPacket.Event.ADD);
        effect.setEffectID(3);
        tracker.observe(effect);

        List<BedrockPacket> clear = tracker.clear();

        assertEquals(List.of(7L), clear.stream().filter(RemoveActorPacket.class::isInstance)
                .map(p -> ((RemoveActorPacket) p).getTargetActorID()).toList());
        assertTrue(clear.stream().anyMatch(p -> p instanceof PlayerListPacket l
                && l.getEntries().getFirst() instanceof PlayerListRemoveEntry r && r.getUuid().equals(listed)));
        assertTrue(clear.stream().anyMatch(p -> p instanceof BossEventPacket b && b.getTargetActorID() == 42
                && b.getEventType() == BossEventUpdateType.REMOVE));
        assertTrue(clear.stream().anyMatch(p -> p instanceof RemoveObjectivePacket r && r.getObjectiveName().equals("sidebar")));
        assertTrue(clear.stream().anyMatch(p -> p instanceof MobEffectPacket m && m.getEffectID() == 3
                && m.getEvent() == MobEffectPacket.Event.REMOVE));
        assertTrue(clear.stream().anyMatch(p -> p instanceof LevelEventPacket l && l.getType() == LevelEvent.STOP_RAINING));
        assertTrue(clear.stream().anyMatch(p -> p instanceof LevelEventPacket l && l.getType() == LevelEvent.STOP_THUNDERSTORM));

        // Everything was forgotten: a second switch only resets the weather.
        assertEquals(2, tracker.clear().size());
    }

    private static AddActorPacket addActor(long id) {
        AddActorPacket packet = new AddActorPacket();
        packet.setTargetActorID(id);
        return packet;
    }
}
