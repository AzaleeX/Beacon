package org.pnx.beacon.proxy.api;

import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.server.BackendServerImpl;

/** Prometheus text exposition of the proxy's state, served at {@code /metrics}. */
final class Metrics {

    private Metrics() {
    }

    static String render(BeaconProxy proxy) {
        StringBuilder out = new StringBuilder(1024);
        gauge(out, "beacon_players", "Players connected to the proxy", proxy.getPlayerCount());
        gauge(out, "beacon_max_players", "Player limit of the proxy", proxy.config().listener().maxPlayers());
        gauge(out, "beacon_uptime_seconds", "Seconds since the proxy started", proxy.getUptime().toSeconds());
        gauge(out, "beacon_maintenance", "1 while the whole network is in maintenance", proxy.maintenance().isNetwork() ? 1 : 0);
        gauge(out, "beacon_bans", "Active bans", proxy.firewall().bans().size());
        gauge(out, "beacon_mutes", "Active network mutes", proxy.chat().mutes().size());
        gauge(out, "beacon_chat_messages_total", "Chat messages players sent through the proxy", proxy.chat().chatMessages());
        gauge(out, "beacon_chat_refused_total", "Chat messages refused (mute, spam, length)", proxy.chat().chatRefused());
        gauge(out, "beacon_commands_refused_total", "Commands dropped by the rate limit or a mute", proxy.chat().commandsRefused());
        gauge(out, "beacon_pending_logins", "Connections accepted and still logging in", proxy.pendingLogins());
        gauge(out, "beacon_network_lag_milliseconds", "Current delay of the slowest network thread",
                proxy.watchdog().currentLagMillis());
        gauge(out, "beacon_network_lag_max_milliseconds", "Longest network thread delay since the previous scrape",
                proxy.watchdog().takeWorstLagMillis());
        gauge(out, "beacon_network_stalls_total", "Times a network thread was stuck for 2 s or more",
                proxy.watchdog().stalls());
        gauge(out, "beacon_backpressure_pauses_total", "Times a relay stopped reading a side that was too fast",
                org.pnx.beacon.proxy.session.ProxiedPlayer.backpressurePauses());
        Runtime runtime = Runtime.getRuntime();
        gauge(out, "beacon_jvm_memory_used_bytes", "Heap in use", runtime.totalMemory() - runtime.freeMemory());
        gauge(out, "beacon_jvm_memory_max_bytes", "Largest heap the JVM may use", runtime.maxMemory());
        gauge(out, "beacon_jvm_threads", "Live platform threads", java.lang.management.ManagementFactory.getThreadMXBean().getThreadCount());
        gauge(out, "beacon_netty_direct_memory_bytes", "Direct memory used by Netty's buffers", nettyDirectMemory());

        header(out, "beacon_server_up", "1 when the server answered the last health check");
        for (BackendServerImpl server : proxy.servers().all()) {
            sample(out, "beacon_server_up", server, server.getStatus().state() == ServerStatus.State.ONLINE ? 1 : 0);
        }
        header(out, "beacon_server_players", "Players the proxy has on the server");
        for (BackendServerImpl server : proxy.servers().all()) {
            sample(out, "beacon_server_players", server, server.getPlayers().size());
        }
        header(out, "beacon_server_latency_milliseconds", "Round trip of the last health check, -1 when unreachable");
        for (BackendServerImpl server : proxy.servers().all()) {
            sample(out, "beacon_server_latency_milliseconds", server, server.getStatus().latencyMillis());
        }
        header(out, "beacon_server_tps", "Ticks per second reported over the Beacon link, -1 when not linked");
        for (BackendServerImpl server : proxy.servers().all()) {
            out.append("beacon_server_tps{server=\"").append(label(server)).append("\"} ")
                    .append(server.getHealth().map(health -> String.format(java.util.Locale.ROOT, "%.2f", health.tps())).orElse("-1"))
                    .append('\n');
        }
        header(out, "beacon_server_memory_bytes", "Heap in use reported over the Beacon link, -1 when not linked");
        for (BackendServerImpl server : proxy.servers().all()) {
            sample(out, "beacon_server_memory_bytes", server, server.getHealth().map(health -> health.memoryUsed()).orElse(-1L));
        }
        header(out, "beacon_server_maintenance", "1 while the server is in maintenance");
        for (BackendServerImpl server : proxy.servers().all()) {
            sample(out, "beacon_server_maintenance", server, proxy.maintenance().isServer(server.getName()) ? 1 : 0);
        }
        return out.toString();
    }

    /** Direct memory of the allocator the channels really use (adaptive by default since Netty 4.2). */
    static long nettyDirectMemory() {
        if (io.netty.buffer.ByteBufAllocator.DEFAULT instanceof io.netty.buffer.ByteBufAllocatorMetricProvider provider) {
            return provider.metric().usedDirectMemory();
        }
        return io.netty.util.internal.PlatformDependent.usedDirectMemory();
    }

    private static void gauge(StringBuilder out, String name, String help, long value) {
        header(out, name, help);
        out.append(name).append(' ').append(value).append('\n');
    }

    private static void header(StringBuilder out, String name, String help) {
        out.append("# HELP ").append(name).append(' ').append(help).append('\n');
        out.append("# TYPE ").append(name).append(" gauge\n");
    }

    private static void sample(StringBuilder out, String name, BackendServerImpl server, long value) {
        out.append(name).append("{server=\"").append(label(server)).append("\"} ").append(value).append('\n');
    }

    private static String label(BackendServerImpl server) {
        return server.getName().replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
