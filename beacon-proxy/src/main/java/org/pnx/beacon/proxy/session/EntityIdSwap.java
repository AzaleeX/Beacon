package org.pnx.beacon.proxy.session;

import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockPacketDefinition;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps a player's entity ids consistent after a fast server switch.
 * <p>
 * The game client keeps the entity id it got from its first server for the whole session. Every other
 * server gives the player a different one, so the two ids are swapped in every packet that carries
 * an entity id: the new server's id for the player becomes the client's, and an entity of the new server
 * that happens to use the client's id gets the server's player id instead. A swap is its own inverse,
 * so the same table serves both directions.
 * <p>
 * Packets are only decoded when their bytes contain one of the swapped ids, and only packet types with
 * entity id fields are considered (found by reflection on the protocol library, so new versions are
 * covered without a list to maintain).
 */
final class EntityIdSwap {

    /** Field names (lower case) of the protocol library that hold entity ids. */
    private static final Set<String> ID_FIELDS = Set.of(
            "entityid", "runtimeid", "runtimeentityid", "uniqueentityid", "uniqueactorid", "actorid", "actoruniqueid",
            "actorruntimeid", "targetruntimeid", "targetactorid", "playerruntimeid", "playerid", "playeruniqueid",
            "entityuniqueid", "ridingruntimeid", "ownerid", "killeruniqueentityid", "itemruntimeid", "interactedentityid",
            "instigatoractorid", "entityactorid", "passengeruniqueid", "npcruntimeid", "petuniqueentityid",
            "targetplayerid", "targetplayerrawid", "targetplayer", "lasttradingplayer", "lasteditplayer", "targeta",
            "targetb");
    private static final String LIBRARY = "org.cloudburstmc.protocol.bedrock.";
    private static final int MAX_DEPTH = 5;

    /** Per class: its entity id fields and the fields worth looking into. */
    private record Shape(List<Field> ids, List<Field> nested) {
    }

    private static final Map<Class<?>, Shape> SHAPES = new ConcurrentHashMap<>();
    private static final Map<BedrockCodec, Set<Integer>> AFFECTED = new ConcurrentHashMap<>();

    private final Map<Long, Long> swap;
    private final List<byte[]> patterns = new ArrayList<>();
    /** Per first byte, the patterns starting with it: one pass over a packet tests them all. */
    private final byte[][][] byFirstByte = new byte[256][][];

    /**
     * @param clientRuntime the runtime id the client knows itself by
     * @param clientUnique  the unique id the client knows itself by
     * @param serverRuntime the runtime id the current server gave the player
     * @param serverUnique  the unique id the current server gave the player
     */
    EntityIdSwap(long clientRuntime, long clientUnique, long serverRuntime, long serverUnique) {
        Map<Long, Long> table = new java.util.HashMap<>();
        table.put(serverRuntime, clientRuntime);
        table.put(clientRuntime, serverRuntime);
        table.put(serverUnique, clientUnique);
        table.put(clientUnique, serverUnique);
        table.entrySet().removeIf(entry -> entry.getKey().equals(entry.getValue()));
        this.swap = Map.copyOf(table);
        for (long id : swap.keySet()) {
            patterns.add(varLong(id));
            patterns.add(varLong((id << 1) ^ (id >> 63)));
            // Some packets write the id as a plain little-endian long: the player's abilities among them.
            patterns.add(longLE(id));
        }
        Map<Integer, List<byte[]>> grouped = new java.util.HashMap<>();
        for (byte[] pattern : patterns) {
            grouped.computeIfAbsent(pattern[0] & 0xFF, first -> new ArrayList<>()).add(pattern);
        }
        grouped.forEach((first, list) -> byFirstByte[first] = list.toArray(byte[][]::new));
    }

    /** Whether nothing needs swapping (the new server picked the same ids). */
    boolean isIdentity() {
        return swap.isEmpty();
    }

    /** Ids of the packets that carry entity ids. */
    static Set<Integer> affectedPackets(BedrockCodec codec) {
        return AFFECTED.computeIfAbsent(codec, ignored -> {
            Set<Integer> ids = new HashSet<>();
            for (int id = 0; id < 1024; id++) {
                try {
                    BedrockPacketDefinition<?> definition = codec.getPacketDefinition(id);
                    if (definition != null && hasIds(definition.getFactory().get().getClass(), 0)) {
                        ids.add(id);
                    }
                } catch (RuntimeException e) {
                    // Not a packet of this version.
                }
            }
            return Set.copyOf(ids);
        });
    }

    /** Cheap test on the raw bytes: could the packet hold one of the swapped ids? */
    boolean mayContain(ByteBuf buffer) {
        if (patterns.isEmpty()) {
            return false;
        }
        int end = buffer.writerIndex();
        // One forEachByte pass: this runs on every movement of every entity, and getByte checks the
        // buffer's bounds and reference count on each call. Most bytes start no pattern and cost one lookup.
        return buffer.forEachByte(buffer.readerIndex(), buffer.readableBytes(), new io.netty.util.ByteProcessor() {
            private int index = buffer.readerIndex();

            @Override
            public boolean process(byte value) {
                int i = index++;
                byte[][] candidates = byFirstByte[value & 0xFF];
                if (candidates != null) {
                    for (byte[] pattern : candidates) {
                        if (i + pattern.length <= end && matches(buffer, i, pattern)) {
                            return false;
                        }
                    }
                }
                return true;
            }
        }) >= 0;
    }

    /** Swaps the ids of {@code packet} in place; returns whether something changed. */
    boolean rewrite(Object packet) {
        return walk(packet, 0);
    }

    private boolean walk(Object value, int depth) {
        if (value == null || depth > MAX_DEPTH) {
            return false;
        }
        if (value instanceof Collection<?> collection) {
            boolean changed = false;
            for (Object element : collection) {
                changed |= walk(element, depth + 1);
            }
            return changed;
        }
        if (value.getClass().isArray()) {
            if (value.getClass().getComponentType().isPrimitive()) {
                return false;
            }
            boolean changed = false;
            for (int i = 0; i < Array.getLength(value); i++) {
                changed |= walk(Array.get(value, i), depth + 1);
            }
            return changed;
        }
        if (!value.getClass().getName().startsWith(LIBRARY)) {
            return false;
        }
        Shape shape = shape(value.getClass());
        boolean changed = false;
        try {
            for (Field field : shape.ids()) {
                long id = field.getLong(value);
                Long replacement = swap.get(id);
                if (replacement != null) {
                    field.setLong(value, replacement);
                    changed = true;
                }
            }
            for (Field field : shape.nested()) {
                changed |= walk(field.get(value), depth + 1);
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        return changed;
    }

    private static boolean hasIds(Class<?> type, int depth) {
        if (depth > 3) {
            return false;
        }
        Shape shape = shape(type);
        if (!shape.ids().isEmpty()) {
            return true;
        }
        for (Field field : shape.nested()) {
            if (field.getType().getName().startsWith(LIBRARY) && hasIds(field.getType(), depth + 1)) {
                return true;
            }
            // Collections: the element type is erased; look at the generic argument when there is one.
            if (field.getGenericType() instanceof java.lang.reflect.ParameterizedType parameterized) {
                for (var argument : parameterized.getActualTypeArguments()) {
                    if (argument instanceof Class<?> element && element.getName().startsWith(LIBRARY)
                            && hasIds(element, depth + 1)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static Shape shape(Class<?> type) {
        return SHAPES.computeIfAbsent(type, ignored -> {
            List<Field> ids = new ArrayList<>();
            List<Field> nested = new ArrayList<>();
            for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                        continue;
                    }
                    Class<?> fieldType = field.getType();
                    if (fieldType == long.class && ID_FIELDS.contains(field.getName().toLowerCase(Locale.ROOT))) {
                        field.setAccessible(true);
                        ids.add(field);
                    } else if (fieldType.getName().startsWith(LIBRARY) && !fieldType.isEnum()
                            || Collection.class.isAssignableFrom(fieldType)
                            || fieldType.isArray() && !fieldType.getComponentType().isPrimitive()) {
                        field.setAccessible(true);
                        nested.add(field);
                    }
                }
            }
            return new Shape(List.copyOf(ids), List.copyOf(nested));
        });
    }

    private static boolean matches(ByteBuf buffer, int index, byte[] pattern) {
        for (int j = 0; j < pattern.length; j++) {
            if (buffer.getByte(index + j) != pattern[j]) {
                return false;
            }
        }
        return true;
    }

    static byte[] longLE(long value) {
        byte[] out = new byte[8];
        for (int i = 0; i < 8; i++) {
            out[i] = (byte) (value >>> (8 * i));
        }
        return out;
    }

    /** Unsigned LEB128, as the protocol writes var-longs. */
    static byte[] varLong(long value) {
        byte[] out = new byte[10];
        int length = 0;
        long remaining = value;
        do {
            byte b = (byte) (remaining & 0x7F);
            remaining >>>= 7;
            if (remaining != 0) {
                b |= (byte) 0x80;
            }
            out[length++] = b;
        } while (remaining != 0);
        return java.util.Arrays.copyOf(out, length);
    }
}
