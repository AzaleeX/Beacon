package org.pnx.beacon.proxy.command;

import org.cloudburstmc.protocol.bedrock.data.command.CommandParam;
import org.cloudburstmc.protocol.bedrock.data.command.CommandParamData;
import org.pnx.beacon.api.player.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.random.RandomGenerator;

/**
 * Target selectors in the player arguments of proxy commands. The game suggests {@code @a @e @n @p @r @s}
 * for every player parameter it is shown, proxy commands included, and a player picking one got
 * "No player named @s is online". They now stand for players, as on the server:
 * <ul>
 *     <li>{@code @s}, {@code @p} and {@code @n}: the player running the command (the proxy does not know
 *     positions, and the nearest player to oneself is oneself);</li>
 *     <li>{@code @r}: one online player at random;</li>
 *     <li>{@code @a} and {@code @e}: {@code all} where the parameter takes it ({@code /send}); elsewhere the
 *     command runs once for each online player.</li>
 * </ul>
 * Only arguments in a player parameter of the command's usage change: free text, such as a message, is
 * left as typed.
 */
final class Selectors {

    private Selectors() {
    }

    /**
     * The argument lists to run {@code args} with: one, or one per player when {@code @a} or {@code @e}
     * fans out. {@code args} itself when nothing needs replacing.
     */
    static List<String[]> expand(String usage, String[] args, Player sender, Collection<? extends Player> online,
                                 RandomGenerator random) {
        List<CommandParamData> parameters = CommandTree.parameters(usage, null);
        List<String[]> runs = new ArrayList<>();
        runs.add(args);
        boolean fannedOut = false;
        for (int i = 0; i < args.length && i < parameters.size(); i++) {
            CommandParamData parameter = parameters.get(i);
            if (parameter.getType() == CommandParam.RAW_TEXT) {
                break; // the rest of the line is text
            }
            if (parameter.getType() != CommandParam.SELECTION) {
                continue;
            }
            String selector = args[i].toLowerCase(Locale.ROOT);
            String replacement = switch (selector) {
                case "@s", "@p", "@n" -> sender.getName();
                case "@r" -> online.isEmpty() ? null
                        : online.stream().skip(random.nextInt(online.size())).findFirst().map(Player::getName).orElse(null);
                case "@a", "@e" -> takesAll(parameter.getName()) ? "all" : null;
                default -> null;
            };
            if (replacement != null) {
                for (String[] run : runs) {
                    run[i] = replacement;
                }
            } else if ((selector.equals("@a") || selector.equals("@e")) && !fannedOut && !online.isEmpty()) {
                fannedOut = true;
                List<String[]> each = new ArrayList<>();
                for (String[] run : runs) {
                    for (Player player : online) {
                        String[] copy = Arrays.copyOf(run, run.length);
                        copy[i] = player.getName();
                        each.add(copy);
                    }
                }
                runs = each;
            }
        }
        return runs;
    }

    /** Whether a parameter such as {@code <player|all|current>} accepts {@code all}. */
    static boolean takesAll(String parameter) {
        for (String choice : parameter.split("\\|")) {
            if (choice.equalsIgnoreCase("all")) {
                return true;
            }
        }
        return false;
    }
}
