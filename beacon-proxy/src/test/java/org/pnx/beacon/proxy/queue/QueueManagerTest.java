package org.pnx.beacon.proxy.queue;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.player.ConnectResult;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueueManagerTest {

    @Test
    void aSendThatDidNotStartKeepsThePlayerInLine() {
        assertTrue(QueueManager.keepsPlace(ConnectResult.Status.SERVER_UNREACHABLE));
        assertTrue(QueueManager.keepsPlace(ConnectResult.Status.IN_PROGRESS));
    }

    @Test
    void anyOtherOutcomeEndsTheWait() {
        assertFalse(QueueManager.keepsPlace(ConnectResult.Status.SUCCESS));
        assertFalse(QueueManager.keepsPlace(ConnectResult.Status.ALREADY_CONNECTED));
        assertFalse(QueueManager.keepsPlace(ConnectResult.Status.CANCELLED));
        assertFalse(QueueManager.keepsPlace(ConnectResult.Status.PLAYER_DISCONNECTED));
    }

    @Test
    void countedPlacesMatchTheSortedLine() {
        java.util.Random random = new java.util.Random(7);
        java.util.List<QueueManager.Entry> line = new java.util.ArrayList<>();
        for (int i = 0; i < 2_000; i++) {
            line.add(new QueueManager.Entry(java.util.UUID.randomUUID(), "games", random.nextInt(4), i));
        }
        java.util.List<QueueManager.Entry> sorted = new java.util.ArrayList<>(line);
        sorted.sort(java.util.Comparator.comparingInt(QueueManager.Entry::priority).reversed()
                .thenComparingLong(QueueManager.Entry::sequence));
        for (int i = 0; i < sorted.size(); i += 37) {
            QueueManager.Entry entry = sorted.get(i);
            long ahead = line.stream().filter(other -> other != entry && QueueManager.isAhead(other, entry)).count();
            org.junit.jupiter.api.Assertions.assertEquals(i, ahead);
        }
    }

    @Test
    void everyLineIsBuiltInOnePassAndSorted() {
        java.util.List<QueueManager.Entry> entries = new java.util.ArrayList<>();
        java.util.Random random = new java.util.Random(3);
        for (int i = 0; i < 3_000; i++) {
            entries.add(new QueueManager.Entry(java.util.UUID.randomUUID(), i % 2 == 0 ? "Games" : "games" + (i % 5),
                    random.nextInt(3), i));
        }
        java.util.Map<String, java.util.List<QueueManager.Entry>> lines = QueueManager.lines(entries);
        org.junit.jupiter.api.Assertions.assertEquals(1_500, lines.get("games").size(), "one line per server, case ignored");
        org.junit.jupiter.api.Assertions.assertEquals(3_000, lines.values().stream().mapToInt(java.util.List::size).sum());
        for (java.util.List<QueueManager.Entry> line : lines.values()) {
            for (int i = 1; i < line.size(); i++) {
                org.junit.jupiter.api.Assertions.assertTrue(QueueManager.isAhead(line.get(i - 1), line.get(i)));
            }
        }
    }
}
