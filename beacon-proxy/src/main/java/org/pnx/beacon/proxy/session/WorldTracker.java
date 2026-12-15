package org.pnx.beacon.proxy.session;

import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.data.LevelEvent;
import org.cloudburstmc.protocol.bedrock.data.payload.common.DimensionType;
import org.cloudburstmc.protocol.bedrock.data.payload.list.PlayerListAddEntry;
import org.cloudburstmc.protocol.bedrock.data.payload.list.PlayerListEntry;
import org.cloudburstmc.protocol.bedrock.data.payload.list.PlayerListRemoveEntry;
import org.cloudburstmc.protocol.bedrock.packet.AddActorPacket;
import org.cloudburstmc.protocol.bedrock.packet.AddItemActorPacket;
import org.cloudburstmc.protocol.bedrock.packet.AddPaintingPacket;
import org.cloudburstmc.protocol.bedrock.packet.AddPlayerPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.BossEventPacket;
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket;
import org.cloudburstmc.protocol.bedrock.packet.LevelEventPacket;
import org.cloudburstmc.protocol.bedrock.packet.MobEffectPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerListPacket;
import org.cloudburstmc.protocol.bedrock.packet.RemoveActorPacket;
import org.cloudburstmc.protocol.bedrock.packet.RemoveObjectivePacket;
import org.cloudburstmc.protocol.bedrock.packet.SetDisplayObjectivePacket;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.HudElement;
import org.cloudburstmc.protocol.bedrock.data.HudVisibility;
import org.cloudburstmc.protocol.bedrock.data.camera.instruction.CameraInstruction;
import org.cloudburstmc.protocol.bedrock.packet.CameraInstructionPacket;
import org.cloudburstmc.protocol.bedrock.packet.ClientboundCloseFormPacket;
import org.cloudburstmc.protocol.bedrock.packet.ModalFormRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerFogPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetHudPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetTitlePacket;
import org.cloudburstmc.protocol.common.util.OptionalBoolean;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Map;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * What a server put on the player's screen that the next server would not take away: entities, player
 * list entries, boss bars, scoreboard objectives, effects, weather. A fast switch removes it all; the
 * client keeps its world otherwise. Also remembers the ids and dimension of the client's first world.
 * <p>
 * Only used when fast switching is on; it reads the packets listed in {@link #TRACKED}.
 */
final class WorldTracker {

    static final Set<Class<? extends BedrockPacket>> TRACKED = Set.of(StartGamePacket.class, AddActorPacket.class,
            AddPlayerPacket.class, AddItemActorPacket.class, AddPaintingPacket.class, RemoveActorPacket.class,
            PlayerListPacket.class, BossEventPacket.class, SetDisplayObjectivePacket.class, RemoveObjectivePacket.class,
            MobEffectPacket.class, ChangeDimensionPacket.class);

    /** More entities than any client shows at once: past it the oldest are forgotten. */
    static final int MAX_ENTITIES = 16_384;
    /** Player list entries, boss bars and objectives kept at most, for the same reason. */
    static final int MAX_LISTED = 16_384;
    static final int MAX_BOSS_BARS = 1_024;
    static final int MAX_OBJECTIVES = 1_024;

    private final Set<Long> entities = new LinkedHashSet<>();
    private final Set<UUID> listed = new LinkedHashSet<>();
    private final Set<Long> bossBars = new LinkedHashSet<>();
    private final Set<String> objectives = new LinkedHashSet<>();
    private final Set<Integer> effects = new HashSet<>();
    /** Screen state the server touched and the client keeps across a fast switch: noted, never decoded. */
    private final EnumSet<Leftover> leftovers = EnumSet.noneOf(Leftover.class);

    /**
     * Screen state a server can set that outlives it on the client: a title on screen, a fog, a custom
     * camera, hidden HUD elements, an open form. Noted from the packet id alone (titles come every tick
     * from some plugins, decoding them all would cost), and reset only when the server used it.
     */
    enum Leftover {
        TITLE(SetTitlePacket.class), FOG(PlayerFogPacket.class), CAMERA(CameraInstructionPacket.class),
        HUD(SetHudPacket.class), FORM(ModalFormRequestPacket.class);

        final Class<? extends BedrockPacket> type;

        Leftover(Class<? extends BedrockPacket> type) {
            this.type = type;
        }

        /** Each kind by its packet id in {@code codec}, in a table indexed by id (null: not a leftover). */
        static Leftover[] byId(BedrockCodec codec) {
            Leftover[] table = new Leftover[1024];
            for (Leftover kind : values()) {
                int id = PacketIdSet.idOf(codec, kind.type);
                if (id >= 0 && id < table.length) {
                    table[id] = kind;
                }
            }
            return table;
        }
    }

    /** Notes that the server used {@code kind}: the next fast switch resets it. */
    void used(Leftover kind) {
        leftovers.add(kind);
    }

    /** The ids the client knows itself by: those of its first StartGame. */
    long clientRuntimeId = -1;
    long clientUniqueId = -1;
    DimensionType dimension;
    /** What the client locked in with its first StartGame. */
    StartGameLock lock;

    /** Updates the record with a packet as the client receives it (ids already swapped). */
    void observe(BedrockPacket packet) {
        switch (packet) {
            case StartGamePacket start -> {
                if (clientRuntimeId < 0) {
                    clientRuntimeId = start.getRuntimeID();
                    clientUniqueId = start.getEntityID();
                    lock = StartGameLock.of(start);
                }
                dimension = start.getSettings().getSpawnSettings().getDimension();
            }
            case AddActorPacket add -> addEntity(add.getTargetActorID());
            case AddPlayerPacket add -> addEntity(add.getTargetActorID());
            case AddItemActorPacket add -> addEntity(add.getTargetActorID());
            case AddPaintingPacket add -> addEntity(add.getTargetActorID());
            case RemoveActorPacket remove -> entities.remove(remove.getTargetActorID());
            case PlayerListPacket list -> {
                for (PlayerListEntry entry : list.getEntries()) {
                    if (entry instanceof PlayerListAddEntry add) {
                        addBounded(listed, add.getUuid(), MAX_LISTED);
                    } else if (entry instanceof PlayerListRemoveEntry remove) {
                        listed.remove(remove.getUuid());
                    }
                }
            }
            case BossEventPacket boss -> {
                switch (boss.getEventType()) {
                    case ADD -> addBounded(bossBars, boss.getTargetActorID(), MAX_BOSS_BARS);
                    case REMOVE -> bossBars.remove(boss.getTargetActorID());
                    default -> {
                    }
                }
            }
            case SetDisplayObjectivePacket display -> addBounded(objectives, display.getObjectiveName(), MAX_OBJECTIVES);
            case RemoveObjectivePacket remove -> objectives.remove(remove.getObjectiveName());
            case MobEffectPacket effect -> {
                if (effect.getTargetRuntimeID() == clientRuntimeId) {
                    if (effect.getEvent() == MobEffectPacket.Event.REMOVE) {
                        effects.remove(effect.getEffectID());
                    } else {
                        effects.add(effect.getEffectID());
                    }
                }
            }
            case ChangeDimensionPacket change -> {
                dimension = change.getDimension();
                // The client drops every entity of the old dimension by itself, often with no RemoveActor:
                // kept, they would pile up for the whole session.
                entities.clear();
            }
            default -> {
            }
        }
    }

    private void addEntity(long id) {
        addBounded(entities, id, MAX_ENTITIES);
    }

    /** Adds {@code value}, forgetting the oldest entry past {@code max}. */
    private static <T> void addBounded(Set<T> set, T value, int max) {
        if (set.add(value) && set.size() > max) {
            // The oldest first: a server that never removes what it adds cannot grow this without end.
            var oldest = set.iterator();
            oldest.next();
            oldest.remove();
        }
    }

    /** Sizes of what is remembered, for tests. */
    int[] sizes() {
        return new int[]{entities.size(), listed.size(), bossBars.size(), objectives.size(), effects.size()};
    }

    /** Packets that take the previous server's things off the screen, then forget them. */
    List<BedrockPacket> clear() {
        List<BedrockPacket> packets = new ArrayList<>();
        for (long entity : entities) {
            if (entity == clientUniqueId) {
                continue;
            }
            RemoveActorPacket remove = new RemoveActorPacket();
            remove.setTargetActorID(entity);
            packets.add(remove);
        }
        if (!listed.isEmpty()) {
            PlayerListPacket list = new PlayerListPacket();
            for (UUID uuid : listed) {
                PlayerListRemoveEntry entry = new PlayerListRemoveEntry();
                entry.setUuid(uuid);
                list.getEntries().add(entry);
            }
            packets.add(list);
        }
        for (long boss : bossBars) {
            BossEventPacket hide = new BossEventPacket();
            hide.setTargetActorID(boss);
            hide.setEventType(org.cloudburstmc.protocol.bedrock.data.payload.boss.BossEventUpdateType.REMOVE);
            packets.add(hide);
        }
        for (String objective : objectives) {
            RemoveObjectivePacket remove = new RemoveObjectivePacket();
            remove.setObjectiveName(objective);
            packets.add(remove);
        }
        for (int effect : effects) {
            MobEffectPacket remove = new MobEffectPacket();
            remove.setTargetRuntimeID(clientRuntimeId);
            remove.setEvent(MobEffectPacket.Event.REMOVE);
            remove.setEffectID(effect);
            packets.add(remove);
        }
        for (Leftover kind : leftovers) {
            packets.add(reset(kind));
        }
        leftovers.clear();
        // Rain and thunder stay on the client until told otherwise; the new server starts its own weather.
        packets.add(weather(LevelEvent.STOP_RAINING));
        packets.add(weather(LevelEvent.STOP_THUNDERSTORM));
        entities.clear();
        listed.clear();
        bossBars.clear();
        objectives.clear();
        effects.clear();
        return packets;
    }

    /** The packet that takes a leftover off the screen. */
    static BedrockPacket reset(Leftover kind) {
        return switch (kind) {
            case TITLE -> {
                SetTitlePacket clear = new SetTitlePacket();
                clear.setTitleType(SetTitlePacket.TitleType.CLEAR);
                clear.setTitleText("");
                clear.setXuid("");
                clear.setPlatformOnlineId("");
                clear.setFilteredTitleMessage("");
                yield clear;
            }
            case FOG -> new PlayerFogPacket(); // an empty fog stack: the biome's own fog again
            case CAMERA -> {
                CameraInstruction instruction = new CameraInstruction();
                instruction.setClear(OptionalBoolean.of(true));
                CameraInstructionPacket packet = new CameraInstructionPacket();
                packet.setCameraInstruction(instruction);
                yield packet;
            }
            case HUD -> {
                SetHudPacket hud = new SetHudPacket();
                hud.getHudElementList().addAll(EnumSet.allOf(HudElement.class));
                hud.setHudVisible(HudVisibility.RESET);
                yield hud;
            }
            case FORM -> new ClientboundCloseFormPacket();
        };
    }

    private static LevelEventPacket weather(LevelEvent event) {
        LevelEventPacket packet = new LevelEventPacket();
        packet.setType(event);
        packet.setPosition(Vector3f.ZERO);
        packet.setData(0);
        return packet;
    }
}
