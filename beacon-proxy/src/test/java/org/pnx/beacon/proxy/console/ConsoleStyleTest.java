package org.pnx.beacon.proxy.console;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.util.Durations;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsoleStyleTest {

    private static BeaconConfig.Console console(String format, boolean colors) {
        Map<String, String> levels = new LinkedHashMap<>();
        levels.put("INFO", "§bINFO ");
        levels.put("WARN", "§eWARN ");
        return new BeaconConfig.Console(true, format, "HH:mm", levels, colors, "§b> ", "");
    }

    @Test
    void formatPlaceholdersBecomeALog4jPattern() {
        String pattern = ConsoleStyle.pattern(console("§8[{time}] {level} {logger}/{thread}: 100% {message}", true));
        assertTrue(pattern.startsWith("%highlightError{%minecraftFormatting{"), pattern);
        assertTrue(pattern.contains("%d{HH:mm}"), pattern);
        assertTrue(pattern.contains("%level{INFO=§bINFO §r, WARN=§eWARN §r}"), pattern);
        assertTrue(pattern.contains("%c{1}/%t"), pattern);
        assertTrue(pattern.contains("100%% %msg"), "a literal % is escaped");

        String plain = ConsoleStyle.pattern(console("{message}", false));
        assertEquals("%minecraftFormatting{%msg}{strip}%n%xEx", plain);
    }

    @Test
    void colourCodes() {
        assertEquals("\u001B[0;96mBeacon\u001B[1m!\u001B[0m", ConsoleStyle.toAnsi("§bBeacon§l!"));
        assertEquals("plain§z", ConsoleStyle.strip("§aplain§z"), "unknown codes stay");
        assertFalse(ConsoleStyle.toAnsi("x").contains("§"));
    }

    @Test
    void durations() {
        assertEquals(Duration.ofMinutes(90), Durations.parse("1h30m").orElseThrow());
        assertEquals(Duration.ofDays(14), Durations.parse("2w").orElseThrow());
        assertTrue(Durations.parse("10").isEmpty());
        assertTrue(Durations.parse("0s").isEmpty());
        assertTrue(Durations.parse("5x").isEmpty());
        assertTrue(Durations.isPermanent("PERM"));
        assertEquals("1h 30m", Durations.format(Duration.ofMinutes(90)));
        assertEquals("2d 3h", Durations.format(Duration.ofHours(51).plusMinutes(10)));
        assertEquals("45s", Durations.format(Duration.ofSeconds(45)));
        assertEquals("1h", Durations.format(Duration.ofHours(1).plusSeconds(5)));
    }
}
