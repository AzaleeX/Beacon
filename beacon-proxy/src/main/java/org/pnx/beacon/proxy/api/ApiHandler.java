package org.pnx.beacon.proxy.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshaker;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshakerFactory;
import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.console.ConsoleStyle;
import org.pnx.beacon.proxy.security.Moderation;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.pnx.beacon.proxy.util.Durations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Handles one API connection: REST requests, or the WebSocket event stream after an upgrade. */
final class ApiHandler extends SimpleChannelInboundHandler<Object> {

    private static final Logger LOGGER = LoggerFactory.getLogger(ApiHandler.class);

    /** Reply of a route: a JSON-serialisable body, or plain text for metrics. */
    private record Reply(HttpResponseStatus status, Object body, String contentType) {

        static Reply ok(Object body) {
            return new Reply(HttpResponseStatus.OK, body, "application/json");
        }

        static Reply error(HttpResponseStatus status, String message) {
            return new Reply(status, Map.of("error", message), "application/json");
        }
    }

    private final BeaconProxy proxy;
    private final ApiServer server;
    private WebSocketServerHandshaker handshaker;

    ApiHandler(BeaconProxy proxy, ApiServer server) {
        this.proxy = proxy;
        this.server = server;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, Object message) {
        if (message instanceof FullHttpRequest request) {
            onRequest(ctx, request);
        } else if (message instanceof WebSocketFrame frame) {
            onFrame(ctx, frame);
        }
    }

    private void onRequest(ChannelHandlerContext ctx, FullHttpRequest request) {
        if (!request.decoderResult().isSuccess()) {
            send(ctx, request, Reply.error(HttpResponseStatus.BAD_REQUEST, "malformed request"));
            return;
        }
        QueryStringDecoder uri = new QueryStringDecoder(request.uri());
        if (uri.path().equals("/api/health") && request.method().equals(HttpMethod.GET)) {
            // For load balancers and container health checks: no token, nothing private.
            send(ctx, request, Reply.ok(Map.of("status", "ok", "players", proxy.getPlayerCount(),
                    "uptimeSeconds", proxy.getUptime().toSeconds())));
            return;
        }
        if (!authorized(request, uri)) {
            send(ctx, request, Reply.error(HttpResponseStatus.UNAUTHORIZED, "missing or wrong token"));
            return;
        }
        String path = uri.path().endsWith("/") && uri.path().length() > 1
                ? uri.path().substring(0, uri.path().length() - 1) : uri.path();
        if (path.equals("/api/events")) {
            upgrade(ctx, request);
            return;
        }
        JsonObject body;
        try {
            String content = request.content().toString(StandardCharsets.UTF_8);
            JsonElement parsed = content.isBlank() ? new JsonObject() : JsonParser.parseString(content);
            if (!parsed.isJsonObject()) {
                // Gson reads a bare word as a string: "body is not valid JSON" beats "target is required".
                send(ctx, request, Reply.error(HttpResponseStatus.BAD_REQUEST, "body must be a JSON object"));
                return;
            }
            body = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            send(ctx, request, Reply.error(HttpResponseStatus.BAD_REQUEST, "body is not valid JSON"));
            return;
        }
        HttpMethod method = request.method();
        request.retain();
        // Actions may wait (a command can restart the proxy): never on the API's network thread.
        CompletableFuture.supplyAsync(() -> route(method, path, body), proxy.blockingExecutor())
                .exceptionally(error -> {
                    LOGGER.warn("API request {} {} failed", method, path, error);
                    return Reply.error(HttpResponseStatus.INTERNAL_SERVER_ERROR, "internal error");
                })
                .thenAccept(reply -> {
                    try {
                        send(ctx, request, reply);
                    } finally {
                        request.release();
                    }
                });
    }

    private boolean authorized(FullHttpRequest request, QueryStringDecoder uri) {
        String header = request.headers().get(HttpHeaderNames.AUTHORIZATION, "");
        String token = header.regionMatches(true, 0, "Bearer ", 0, 7) ? header.substring(7).trim() : null;
        if (token == null) {
            List<String> query = uri.parameters().get("token");
            token = query == null || query.isEmpty() ? "" : query.getFirst();
        }
        return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                server.settings().token().getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ routes

    private Reply route(HttpMethod method, String path, JsonObject body) {
        String[] parts = path.split("/");
        boolean get = method.equals(HttpMethod.GET);
        boolean post = method.equals(HttpMethod.POST);
        return switch (path) {
            case "/metrics" -> get ? new Reply(HttpResponseStatus.OK, Metrics.render(proxy), "text/plain; version=0.0.4")
                    : methodNotAllowed();
            case "/api/status" -> get ? Reply.ok(server.status()) : methodNotAllowed();
            case "/api/players" -> get ? Reply.ok(proxy.getPlayers().stream().map(server::player).toList()) : methodNotAllowed();
            case "/api/servers" -> get ? Reply.ok(proxy.servers().all().stream().map(server::server).toList()) : methodNotAllowed();
            case "/api/bans" -> get ? Reply.ok(proxy.firewall().bans()) : post ? ban(body) : methodNotAllowed();
            case "/api/broadcast" -> post ? broadcast(body) : methodNotAllowed();
            case "/api/maintenance" -> post ? maintenance(body) : methodNotAllowed();
            case "/api/command" -> post ? command(body) : methodNotAllowed();
            case "/api/mutes" -> get ? Reply.ok(proxy.chat().mutes()) : post ? mute(body) : methodNotAllowed();
            default -> {
                if (parts.length == 4 && path.startsWith("/api/players/") && get) {
                    yield proxy.getPlayer(parts[3]).<Reply>map(player -> Reply.ok(server.player(player)))
                            .orElse(Reply.error(HttpResponseStatus.NOT_FOUND, "player not online"));
                }
                if (parts.length == 5 && path.startsWith("/api/players/") && post) {
                    yield playerAction(parts[3], parts[4], body);
                }
                if (parts.length == 5 && path.startsWith("/api/servers/") && parts[4].equals("command") && post) {
                    Optional<BackendServerImpl> target = proxy.servers().get(parts[3]);
                    String command = string(body, "command");
                    if (target.isEmpty() || command.isEmpty()) {
                        yield Reply.error(HttpResponseStatus.BAD_REQUEST, "unknown server or missing command");
                    }
                    yield proxy.getMessenger().dispatchCommand(target.get(), command)
                            ? Reply.ok(Map.of("sent", true))
                            : Reply.error(HttpResponseStatus.CONFLICT, "server not linked");
                }
                if (parts.length == 4 && path.startsWith("/api/mutes/") && method.equals(HttpMethod.DELETE)) {
                    String target = QueryStringDecoder.decodeComponent(parts[3]);
                    yield proxy.chat().unmute(target) ? Reply.ok(Map.of("unmuted", target))
                            : Reply.error(HttpResponseStatus.NOT_FOUND, target + " is not muted");
                }
                if (path.startsWith("/api/bans/") && path.length() > "/api/bans/".length()
                        && method.equals(HttpMethod.DELETE)) {
                    // The rest of the path: a range such as 192.168.1.0/24 holds a slash (sent as is or as %2F,
                    // which the path decoding turns back into one).
                    String target = path.substring("/api/bans/".length());
                    yield proxy.firewall().unban(target) ? Reply.ok(Map.of("unbanned", target))
                            : Reply.error(HttpResponseStatus.NOT_FOUND, "no ban for " + target);
                }
                yield Reply.error(HttpResponseStatus.NOT_FOUND, "unknown endpoint " + path);
            }
        };
    }

    private static Reply methodNotAllowed() {
        return Reply.error(HttpResponseStatus.METHOD_NOT_ALLOWED, "method not allowed");
    }

    private Reply playerAction(String name, String action, JsonObject body) {
        Optional<Player> player = proxy.getPlayer(name);
        if (player.isEmpty()) {
            return Reply.error(HttpResponseStatus.NOT_FOUND, "player not online");
        }
        return switch (action) {
            case "send" -> {
                Optional<BackendServerImpl> target = proxy.servers().get(string(body, "server"));
                if (target.isEmpty()) {
                    yield Reply.error(HttpResponseStatus.BAD_REQUEST, "unknown server");
                }
                // A switch that never settles (a server that stops answering mid-login) must not hold the request.
                String result;
                try {
                    result = player.get().connect(target.get()).get(30, java.util.concurrent.TimeUnit.SECONDS)
                            .status().name().toLowerCase();
                } catch (java.util.concurrent.TimeoutException e) {
                    result = "pending";
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt(); // Beacon is stopping: let the pool see it
                    result = "failed";
                } catch (Exception e) {
                    result = "failed";
                }
                yield Reply.ok(Map.of("result", result));
            }
            case "kick" -> {
                player.get().disconnect(string(body, "reason").isEmpty() ? "Kicked" : string(body, "reason"));
                yield Reply.ok(Map.of("kicked", player.get().getName()));
            }
            case "message" -> {
                if (string(body, "message").isEmpty()) {
                    yield Reply.error(HttpResponseStatus.BAD_REQUEST, "message is required");
                }
                player.get().sendMessage(string(body, "message"));
                yield Reply.ok(Map.of("sent", true));
            }
            case "title" -> {
                if (string(body, "title").isEmpty()) {
                    yield Reply.error(HttpResponseStatus.BAD_REQUEST, "title is required");
                }
                player.get().sendTitle(string(body, "title"), string(body, "subtitle"), 10, 70, 20);
                yield Reply.ok(Map.of("sent", true));
            }
            default -> Reply.error(HttpResponseStatus.NOT_FOUND, "unknown action " + action);
        };
    }

    private Reply mute(JsonObject body) {
        String target = string(body, "player");
        if (target.isEmpty()) {
            return Reply.error(HttpResponseStatus.BAD_REQUEST, "player is required");
        }
        String reason = string(body, "reason").isEmpty() ? "Muted by an operator" : string(body, "reason");
        String durationText = string(body, "duration");
        Duration duration = null;
        if (!durationText.isEmpty() && !Durations.isPermanent(durationText)) {
            // A typo used to mute for good: refuse it, as bans do.
            Optional<Duration> parsed = Durations.parse(durationText);
            if (parsed.isEmpty()) {
                return Reply.error(HttpResponseStatus.BAD_REQUEST, "duration must look like 30m, 12h, 7d or perm");
            }
            duration = parsed.get();
        }
        return Reply.ok(proxy.chat().mute(target, duration, reason, "api"));
    }

    private Reply broadcast(JsonObject body) {
        String message = string(body, "message");
        String title = string(body, "title");
        if (message.isEmpty() && title.isEmpty()) {
            return Reply.error(HttpResponseStatus.BAD_REQUEST, "message or title is required");
        }
        if (!message.isEmpty()) {
            proxy.broadcast(message);
        }
        if (!title.isEmpty()) {
            String subtitle = string(body, "subtitle");
            proxy.getPlayers().forEach(player -> player.sendTitle(title, subtitle, 10, 70, 20));
        }
        return Reply.ok(Map.of("players", proxy.getPlayerCount()));
    }

    /** A true/false field, given as a JSON boolean or the strings "true"/"false"; empty for anything else. */
    static Optional<Boolean> flag(JsonObject body, String key) {
        JsonElement value = body.get(key);
        if (value == null || !value.isJsonPrimitive()) {
            return Optional.empty();
        }
        if (value.getAsJsonPrimitive().isBoolean()) {
            return Optional.of(value.getAsBoolean());
        }
        String text = value.getAsString().trim();
        return text.equalsIgnoreCase("true") ? Optional.of(true)
                : text.equalsIgnoreCase("false") ? Optional.of(false) : Optional.empty();
    }

    private Reply maintenance(JsonObject body) {
        Optional<Boolean> switchedOn = flag(body, "enabled");
        if (switchedOn.isEmpty()) {
            // Anything but true or false used to read as false: "yes" lifted the maintenance it meant to start.
            return Reply.error(HttpResponseStatus.BAD_REQUEST, "enabled (true/false) is required");
        }
        boolean enabled = switchedOn.get();
        String delayText = string(body, "delay");
        Optional<Duration> parsedDelay = delayText.isEmpty() ? Optional.of(Duration.ZERO) : Durations.parse(delayText);
        if (parsedDelay.isEmpty()) {
            return Reply.error(HttpResponseStatus.BAD_REQUEST, "delay must look like 30s, 5m or 1h");
        }
        Duration delay = parsedDelay.get();
        String target = string(body, "server");
        if (target.isEmpty() || target.equalsIgnoreCase("network")) {
            proxy.maintenance().setNetwork(enabled, delay);
        } else {
            Optional<BackendServerImpl> server = proxy.servers().get(target);
            if (server.isEmpty()) {
                return Reply.error(HttpResponseStatus.BAD_REQUEST, "unknown server");
            }
            proxy.maintenance().setServer(server.get(), enabled, delay);
        }
        return Reply.ok(Map.of("network", proxy.maintenance().isNetwork(), "servers", proxy.maintenance().servers(),
                "pending", proxy.maintenance().pending()));
    }

    private Reply ban(JsonObject body) {
        String target = string(body, "target");
        if (target.isEmpty()) {
            return Reply.error(HttpResponseStatus.BAD_REQUEST, "target is required");
        }
        String durationText = string(body, "duration");
        Duration duration = null;
        if (!durationText.isEmpty() && !Durations.isPermanent(durationText)) {
            Optional<Duration> parsed = Durations.parse(durationText);
            if (parsed.isEmpty()) {
                return Reply.error(HttpResponseStatus.BAD_REQUEST, "duration must look like 30m, 12h, 7d or perm");
            }
            duration = parsed.get();
        }
        String reason = string(body, "reason").isEmpty() ? "Banned by an operator" : string(body, "reason");
        Moderation.Outcome outcome = Moderation.ban(proxy, target, duration, reason, "API");
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("ban", outcome.ban());
        json.put("disconnected", outcome.disconnected());
        return Reply.ok(json);
    }

    private Reply command(JsonObject body) {
        String line = string(body, "command");
        if (line.isEmpty()) {
            return Reply.error(HttpResponseStatus.BAD_REQUEST, "command is required");
        }
        List<String> output = new ArrayList<>();
        CommandSource source = new CommandSource() {
            @Override
            public String getName() {
                return "API";
            }

            @Override
            public void sendMessage(String message) {
                synchronized (output) {
                    for (String part : message.split("\n")) {
                        output.add(ConsoleStyle.strip(part));
                    }
                }
            }

            @Override
            public boolean hasPermission(String permission) {
                return true;
            }
        };
        boolean handled = proxy.getCommandManager().execute(source, line);
        synchronized (output) {
            return Reply.ok(Map.of("handled", handled, "output", List.copyOf(output)));
        }
    }

    private static String string(JsonObject body, String key) {
        JsonElement value = body.get(key);
        return value == null || value.isJsonNull() || !value.isJsonPrimitive() ? "" : value.getAsString().trim();
    }

    // ------------------------------------------------------------------ WebSocket

    private void upgrade(ChannelHandlerContext ctx, FullHttpRequest request) {
        String location = "ws://" + request.headers().get(HttpHeaderNames.HOST, "localhost") + "/api/events";
        handshaker = new WebSocketServerHandshakerFactory(location, null, false).newHandshaker(request);
        if (handshaker == null) {
            WebSocketServerHandshakerFactory.sendUnsupportedVersionResponse(ctx.channel());
            return;
        }
        handshaker.handshake(ctx.channel(), request).addListener(future -> {
            if (future.isSuccess()) {
                server.addSocket(ctx.channel());
                server.publish("hello", server.status());
            }
        });
    }

    private void onFrame(ChannelHandlerContext ctx, WebSocketFrame frame) {
        if (frame instanceof CloseWebSocketFrame close) {
            handshaker.close(ctx.channel(), close.retain());
        } else if (frame instanceof PingWebSocketFrame ping) {
            ctx.writeAndFlush(new PongWebSocketFrame(ping.content().retain()));
        }
        // Clients only listen; anything else they send is ignored.
    }

    // ------------------------------------------------------------------ responses

    private void send(ChannelHandlerContext ctx, FullHttpRequest request, Reply reply) {
        byte[] bytes = reply.body() instanceof String text
                ? text.getBytes(StandardCharsets.UTF_8)
                : server.gson().toJson(reply.body()).getBytes(StandardCharsets.UTF_8);
        FullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, reply.status(),
                Unpooled.wrappedBuffer(bytes));
        response.headers()
                .set(HttpHeaderNames.CONTENT_TYPE, reply.contentType() + (reply.contentType().contains("charset") ? "" : "; charset=utf-8"))
                .setInt(HttpHeaderNames.CONTENT_LENGTH, bytes.length);
        boolean keepAlive = HttpUtil.isKeepAlive(request);
        if (keepAlive) {
            response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE);
        }
        var future = ctx.writeAndFlush(response);
        if (!keepAlive) {
            future.addListener(ChannelFutureListener.CLOSE);
        }
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object event) throws Exception {
        if (event instanceof io.netty.handler.timeout.IdleStateEvent) {
            // A browser keeping a connection open, or a client that never finishes its request: close it.
            // WebSocket clients only listen, so they stay.
            if (!server.isSocket(ctx.channel())) {
                ctx.close();
            }
            return;
        }
        super.userEventTriggered(ctx, event);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        if (cause instanceof java.io.IOException) {
            LOGGER.debug("API connection error", cause);
        } else {
            LOGGER.warn("API request failed", cause);
        }
        ctx.close();
    }
}
