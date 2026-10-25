package org.pnx.beacon.proxy.security;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Address ranges with a value each (a country, an AS number...), searched in O(log n): big GeoIP and
 * reputation lists stay fast whatever their size. Build it with {@link #add}, then {@link #build} once.
 *
 * @param <V> the value of a range
 */
final class IpIntervals<V> {

    /** A range as two 128-bit numbers (IPv4 lives in the low 32 bits), each split in two longs. */
    private record Range<V>(boolean v6, long startHigh, long startLow, long endHigh, long endLow, V value) {
    }

    private final List<Range<V>> pending = new ArrayList<>();
    private List<Range<V>> v4 = List.of();
    private List<Range<V>> v6 = List.of();

    void add(InetAddress start, InetAddress end, V value) {
        byte[] from = start.getAddress();
        byte[] to = end.getAddress();
        if (from.length != to.length) {
            throw new IllegalArgumentException("mixed IPv4 and IPv6 range");
        }
        pending.add(new Range<>(from.length == 16, high(from), low(from), high(to), low(to), value));
    }

    void add(IpRange range, V value) {
        byte[] network = range.network();
        byte[] last = network.clone();
        for (int bit = range.prefix(); bit < network.length * 8; bit++) {
            last[bit / 8] |= (byte) (0x80 >>> (bit % 8));
        }
        pending.add(new Range<>(network.length == 16, high(network), low(network), high(last), low(last), value));
    }

    /**
     * Sorts the ranges. With {@code merge}, overlapping ranges are joined, keeping the first value: right
     * for lists where only "is it listed" matters. Without it, ranges must not overlap.
     */
    IpIntervals<V> build(boolean merge) {
        v4 = sorted(pending.stream().filter(range -> !range.v6()).toList(), merge);
        v6 = sorted(pending.stream().filter(Range::v6).toList(), merge);
        pending.clear();
        return this;
    }

    int size() {
        return v4.size() + v6.size();
    }

    Optional<V> find(InetAddress address) {
        byte[] bytes = address.getAddress();
        List<Range<V>> ranges = bytes.length == 16 ? v6 : v4;
        long high = high(bytes);
        long low = low(bytes);
        int lo = 0;
        int hi = ranges.size() - 1;
        Range<V> candidate = null;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            Range<V> range = ranges.get(mid);
            if (compare(range.startHigh(), range.startLow(), high, low) <= 0) {
                candidate = range;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (candidate != null && compare(high, low, candidate.endHigh(), candidate.endLow()) <= 0) {
            return Optional.of(candidate.value());
        }
        return Optional.empty();
    }

    private static <V> List<Range<V>> sorted(List<Range<V>> ranges, boolean merge) {
        List<Range<V>> sorted = new ArrayList<>(ranges);
        sorted.sort(Comparator.<Range<V>, Long>comparing(Range::startHigh, Long::compareUnsigned)
                .thenComparing(Range::startLow, Long::compareUnsigned));
        if (!merge) {
            return sorted;
        }
        List<Range<V>> merged = new ArrayList<>();
        for (Range<V> range : sorted) {
            Range<V> last = merged.isEmpty() ? null : merged.getLast();
            if (last != null && compare(range.startHigh(), range.startLow(), last.endHigh(), last.endLow()) <= 0) {
                if (compare(range.endHigh(), range.endLow(), last.endHigh(), last.endLow()) > 0) {
                    merged.set(merged.size() - 1, new Range<>(last.v6(), last.startHigh(), last.startLow(),
                            range.endHigh(), range.endLow(), last.value()));
                }
            } else {
                merged.add(range);
            }
        }
        return merged;
    }

    private static int compare(long highA, long lowA, long highB, long lowB) {
        int high = Long.compareUnsigned(highA, highB);
        return high != 0 ? high : Long.compareUnsigned(lowA, lowB);
    }

    private static long high(byte[] address) {
        return address.length == 16 ? toLong(address, 0) : 0;
    }

    private static long low(byte[] address) {
        return address.length == 16 ? toLong(address, 8) : toLong(address, 0) >>> 32;
    }

    private static long toLong(byte[] bytes, int offset) {
        long value = 0;
        for (int i = 0; i < 8; i++) {
            value <<= 8;
            if (offset + i < bytes.length) {
                value |= bytes[offset + i] & 0xFF;
            }
        }
        return value;
    }
}
