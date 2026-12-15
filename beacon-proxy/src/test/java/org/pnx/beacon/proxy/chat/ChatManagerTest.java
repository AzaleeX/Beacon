package org.pnx.beacon.proxy.chat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.config.ConfigLoader;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatManagerTest {

    private final AtomicLong now = new AtomicLong(1_000_000);

    private static BeaconConfig.Chat settings(List<String> words) {
        return new BeaconConfig.Chat(1000, true, 20, words, "***", List.of("me", "say", "tell"), "", "",
                List.of(), 3, 5, false);
    }

    private ChatManager manager(Path dir, BeaconConfig.Chat chat) throws Exception {
        BeaconConfig.Messages messages = ConfigLoader.load(dir.resolve("config.yml")).messages();
        return new ChatManager(null, () -> chat, () -> messages, dir.resolve("chat.json"), now::get);
    }

    /** A player with a name and no permission. */
    static Player player(String name) {
        return (Player) java.lang.reflect.Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "hasPermission" -> false;
                    case "hashCode" -> name.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    @Test
    void antiSpamLengthAndRepeats(@TempDir Path dir) throws Exception {
        ChatManager chat = manager(dir, settings(List.of()));
        Player steve = player("Steve");
        assertTrue(chat.chat(steve, "hello").allowed());
        assertFalse(chat.chat(steve, "again").allowed(), "too fast");
        now.addAndGet(1500);
        assertFalse(chat.chat(steve, "HELLO ").allowed(), "same message as before");
        assertTrue(chat.chat(steve, "something else").allowed());
        now.addAndGet(1500);
        assertFalse(chat.chat(steve, "a message far too long for the limit").allowed());
        assertEquals(5, chat.chatMessages());
        assertEquals(3, chat.chatRefused());
    }

    @Test
    void idleSpamCountersAreForgottenButRecentOnesStay(@TempDir Path dir) throws Exception {
        ChatManager chat = manager(dir, settings(List.of()));
        chat.chat(player("Steve"), "hello");
        now.addAndGet(20_000);
        chat.chat(player("Alex"), "hi");
        chat.forgetIdle(now.get() + 30_000);
        assertEquals(2, chat.trackedActivity(), "the repeat check still needs both");
        chat.forgetIdle(now.get() + 50_000);
        assertEquals(1, chat.trackedActivity(), "Steve has been idle past every window");
        chat.forgetIdle(now.get() + 3_600_000);
        assertEquals(0, chat.trackedActivity());
        // Forgotten counters start afresh: Steve may say the same thing again.
        now.addAndGet(3_600_000);
        assertTrue(chat.chat(player("Steve"), "hello").allowed());
    }

    @Test
    void filterMasksWholeWordsOnly(@TempDir Path dir) throws Exception {
        ChatManager chat = manager(dir, settings(List.of("bad", "très")));
        assertEquals("this is *** and *** but badge stays", chat.filter("this is bad and BAD but badge stays"));
        assertEquals("c'est *** bien", chat.filter("c'est TRÈS bien"));
    }

    @Test
    void mutesBlockChatAndMutedCommandsThenExpire(@TempDir Path dir) throws Exception {
        ChatManager chat = manager(dir, settings(List.of()));
        Player alex = player("Alex");
        chat.mute("alex", Duration.ofMinutes(10), "spam", "Admin");
        assertFalse(chat.chat(alex, "hi").allowed());
        assertTrue(chat.refuseMutedCommand(alex, "/me waves").isPresent());
        assertTrue(chat.refuseMutedCommand(alex, "minecraft:tell Bob hi").isPresent());
        assertTrue(chat.refuseMutedCommand(alex, "/spawn").isEmpty());
        assertEquals("in 10m", chat.expiry(chat.muteOf("ALEX").orElseThrow()));
        now.addAndGet(Duration.ofMinutes(11).toMillis());
        assertTrue(chat.muteOf("Alex").isEmpty());
        assertTrue(chat.chat(alex, "back").allowed());
    }

    @Test
    void commandRateAndSwitchCooldown(@TempDir Path dir) throws Exception {
        ChatManager chat = manager(dir, settings(List.of()));
        Player bob = player("Bob");
        assertTrue(chat.allowCommand(bob));
        assertTrue(chat.allowCommand(bob));
        assertTrue(chat.allowCommand(bob));
        assertFalse(chat.allowCommand(bob), "4th command within a second");
        now.addAndGet(1000);
        assertTrue(chat.allowCommand(bob));

        assertEquals(Optional.empty(), chat.switchCooldown(bob));
        now.addAndGet(2000);
        assertEquals(Optional.of(3L), chat.switchCooldown(bob));
        now.addAndGet(3000);
        assertEquals(Optional.empty(), chat.switchCooldown(bob));
    }

    @Test
    void ignoresAndMutesSurviveARestart(@TempDir Path dir) throws Exception {
        ChatManager chat = manager(dir, settings(List.of()));
        assertTrue(chat.toggleIgnore("Steve", "Griefer"));
        assertFalse(chat.toggleMessages("Alex"));
        chat.mute("Spammer", null, "spam", "Admin");
        chat.saveIfChanged();

        ChatManager reloaded = manager(dir, settings(List.of()));
        reloaded.load();
        assertTrue(reloaded.ignores("steve", "GRIEFER"));
        assertFalse(reloaded.acceptsMessages("alex"));
        assertTrue(reloaded.muteOf("spammer").orElseThrow().isPermanent());
        assertFalse(reloaded.toggleIgnore("Steve", "Griefer"), "toggling again stops ignoring");
        assertFalse(reloaded.ignores("steve", "griefer"));
    }

    @Test
    void ignoreListsAreCapped(@TempDir Path dir) throws Exception {
        ChatManager chat = manager(dir, settings(List.of()));
        for (int i = 0; i < ChatManager.MAX_IGNORED; i++) {
            assertTrue(chat.toggleIgnore("Steve", "Player" + i));
        }
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> chat.toggleIgnore("Steve", "OneTooMany"));
        assertFalse(chat.toggleIgnore("Steve", "player5"), "unignoring still works when full");
        assertTrue(chat.toggleIgnore("Steve", "OneTooMany"), "and makes room");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> chat.toggleIgnore("Alex", "x".repeat(ChatManager.MAX_NAME_LENGTH + 1)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> chat.toggleIgnore("Alex", "§cRed"));
    }

    @Test
    void oneCombinedPatternMasksEveryWordLongestFirst() {
        java.util.regex.Pattern pattern = ChatManager.compile(List.of("noob", "noobie", "", "noob"));
        org.junit.jupiter.api.Assertions.assertEquals("*, * and noobs",
                pattern.matcher("Noob, noobie and noobs").replaceAll("*"));
        org.junit.jupiter.api.Assertions.assertNull(ChatManager.compile(List.of()));
    }

    @Test
    void concurrentIgnoresNeverLoseAName(@TempDir Path dir) throws Exception {
        ChatManager chat = manager(dir, settings(List.of()));
        for (int round = 0; round < 200; round++) {
            // Two threads: one adds then removes a name (emptying the list), the other adds another name.
            Thread flip = Thread.ofPlatform().start(() -> {
                chat.toggleIgnore("Alice", "Temp");
                chat.toggleIgnore("Alice", "Temp");
            });
            String kept = "Kept" + round;
            Thread add = Thread.ofPlatform().start(() -> chat.toggleIgnore("Alice", kept));
            flip.join();
            add.join();
            assertTrue(chat.ignores("Alice", kept), "round " + round);
            chat.toggleIgnore("Alice", kept);
        }
        assertTrue(chat.ignored("Alice").isEmpty());
    }
}
