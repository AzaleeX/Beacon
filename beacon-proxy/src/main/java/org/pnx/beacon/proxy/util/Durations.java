package org.pnx.beacon.proxy.util;

import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Short human durations: {@code 30s}, {@code 10m}, {@code 2h}, {@code 7d}, {@code 1w}, combinable ({@code 1h30m}). */
public final class Durations {

    private static final Pattern PART = Pattern.compile("(\\d{1,9})([smhdw])");
    private static final Pattern WHOLE = Pattern.compile("(\\d{1,9}[smhdw])+");

    private Durations() {
    }

    /** Parses a duration; empty when {@code text} is not one. */
    public static Optional<Duration> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String value = text.trim().toLowerCase(Locale.ROOT);
        if (!WHOLE.matcher(value).matches()) {
            return Optional.empty();
        }
        Duration total = Duration.ZERO;
        Matcher matcher = PART.matcher(value);
        while (matcher.find()) {
            long amount = Long.parseLong(matcher.group(1));
            total = total.plus(switch (matcher.group(2)) {
                case "s" -> Duration.ofSeconds(amount);
                case "m" -> Duration.ofMinutes(amount);
                case "h" -> Duration.ofHours(amount);
                case "d" -> Duration.ofDays(amount);
                default -> Duration.ofDays(amount * 7);
            });
        }
        return total.isZero() ? Optional.empty() : Optional.of(total);
    }

    /**
     * Whether {@code text} was meant as a duration, right or wrong: it starts with a digit. A command whose
     * duration is optional (a reason may follow the target) refuses such a word that does not parse, rather
     * than read "30minutes" or "0m" as the start of the reason and ban or mute for good.
     */
    public static boolean looksLikeDuration(String text) {
        String value = text == null ? "" : text.trim();
        return !value.isEmpty() && Character.isDigit(value.charAt(0));
    }

    /** Whether {@code text} means "forever". */
    public static boolean isPermanent(String text) {
        return text != null && switch (text.trim().toLowerCase(Locale.ROOT)) {
            case "perm", "permanent", "forever", "never" -> true;
            default -> false;
        };
    }

    /** Formats a duration the short way, largest units first: {@code 1d 2h}, {@code 5m 30s}, {@code 10s}. */
    public static String format(Duration duration) {
        long seconds = Math.max(0, (duration.toMillis() + 999) / 1000);
        if (seconds == 0) {
            return "0s";
        }
        StringBuilder out = new StringBuilder();
        long[] units = {86_400, 3600, 60, 1};
        String[] names = {"d", "h", "m", "s"};
        int shown = 0;
        for (int i = 0; i < units.length && shown < 2; i++) {
            long amount = seconds / units[i];
            if (amount > 0) {
                out.append(out.isEmpty() ? "" : " ").append(amount).append(names[i]);
                seconds -= amount * units[i];
                shown++;
            } else if (shown > 0) {
                break;
            }
        }
        return out.toString();
    }
}
