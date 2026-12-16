package de.musicbot.web;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.musicbot.MusicBotClient;
import de.musicbot.api.LibraryEntry;
import de.musicbot.api.LogEntry;
import de.musicbot.api.PlayerState;
import de.musicbot.api.TrackInfo;
import de.musicbot.config.BotConfig;
import de.musicbot.service.MusicBotService;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Small HTTP server for the control panel and the REST API.
 * <ul>
 *     <li>{@code GET /} - the panel page</li>
 *     <li>{@code GET /api/state?since=<id>} - player state, queue, library and new log lines (used by the panel)</li>
 *     <li>{@code POST /api/command} - {@code {"command": "play ..."}} (used by the panel)</li>
 *     <li>{@code /api/v1/...} - the REST API, see {@link RestApi}</li>
 * </ul>
 * API calls need the header {@code Authorization: Bearer <webPanelPassword>}.
 */
public class WebPanel {

    private static final int MAX_BODY = 4096;
    private static final Gson GSON = new Gson();
    /** Failed logins wait one after another, so passwords can be guessed at most once per second. */
    private static final ReentrantLock FAILED_LOGIN = new ReentrantLock(true);

    private final BotConfig config;
    private final MusicBotService service;
    private final RestApi rest;
    private HttpServer server;
    private ExecutorService executor;
    private byte[] page;

    public WebPanel(BotConfig config, MusicBotService service) {
        this.config = config;
        this.service = service;
        this.rest = new RestApi(service);
    }

    public synchronized void start() throws IOException {
        if (server != null) return;
        try (InputStream in = WebPanel.class.getResourceAsStream("/assets/musicbot/web/index.html")) {
            if (in == null) throw new IOException("index.html missing in mod jar");
            page = in.readAllBytes();
        }
        server = HttpServer.create(new InetSocketAddress(config.webPanelBind, config.webPanelPort), 32);
        // virtual threads: event streams keep their request open
        executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("musicbot-web-", 0).factory());
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
        MusicBotClient.LOGGER.info("Web panel running: {}", urls());
    }

    public synchronized void stop() {
        if (server == null) return;
        server.stop(0);
        executor.shutdownNow();
        server = null;
    }

    public boolean isRunning() {
        return server != null;
    }

    /** Addresses the panel can be reached at, e.g. {@code http://192.168.1.20:8095} */
    public List<String> urls() {
        List<String> urls = new ArrayList<>();
        if (!config.webPanelBind.equals("0.0.0.0")) {
            urls.add("http://" + config.webPanelBind + ":" + config.webPanelPort);
            return urls;
        }
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                for (InetAddress address : Collections.list(nif.getInetAddresses())) {
                    if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                        urls.add("http://" + address.getHostAddress() + ":" + config.webPanelPort);
                    }
                }
            }
        } catch (IOException ignored) {
        }
        if (urls.isEmpty()) urls.add("http://localhost:" + config.webPanelPort);
        return urls;
    }

    // ---------------------------------------------------------------- HTTP

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            Headers headers = exchange.getResponseHeaders();
            headers.add("X-Content-Type-Options", "nosniff");
            headers.add("Cache-Control", "no-store");

            if (path.equals("/") && method.equals("GET")) {
                send(exchange, 200, "text/html; charset=utf-8", page);
                return;
            }
            if (!path.startsWith("/api/")) {
                send(exchange, 404, "text/plain", "Not found".getBytes(StandardCharsets.UTF_8));
                return;
            }
            boolean cors = cors(exchange);
            if (method.equals("OPTIONS")) {
                // CORS preflight of a browser app on another origin
                if (cors) {
                    headers.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
                    headers.set("Access-Control-Allow-Headers", "Authorization, Content-Type");
                    headers.set("Access-Control-Max-Age", "600");
                }
                exchange.sendResponseHeaders(cors ? 204 : 403, -1);
                return;
            }
            if (!authorized(exchange, path)) {
                FAILED_LOGIN.lock();
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    FAILED_LOGIN.unlock();
                }
                sendJson(exchange, 401, error("Wrong password"));
                return;
            }
            if (path.equals(RestApi.PREFIX) || path.startsWith(RestApi.PREFIX + "/")) {
                rest.handle(exchange, path);
                return;
            }
            switch (path) {
                case "/api/state" -> {
                    if (!method.equals("GET")) {
                        sendJson(exchange, 405, error("GET expected"));
                        return;
                    }
                    sendJson(exchange, 200, panelState(parseSince(exchange.getRequestURI().getQuery())));
                }
                case "/api/command" -> {
                    if (!method.equals("POST")) {
                        sendJson(exchange, 405, error("POST expected"));
                        return;
                    }
                    command(exchange);
                }
                default -> sendJson(exchange, 404, error("Unknown endpoint"));
            }
        } catch (Exception e) {
            MusicBotClient.LOGGER.warn("Web panel request failed", e);
        }
    }

    /** Adds the CORS headers if the request comes from an origin in {@code webApiCorsOrigins}. */
    private boolean cors(HttpExchange exchange) {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin == null || !originAllowed(config.webApiCorsOrigins, origin)) return false;
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
        exchange.getResponseHeaders().add("Vary", "Origin");
        return true;
    }

    static boolean originAllowed(List<String> allowed, String origin) {
        String normalized = stripSlash(origin.trim()).toLowerCase(Locale.ROOT);
        for (String entry : List.copyOf(allowed)) {
            if (entry == null) continue;
            String e = stripSlash(entry.trim()).toLowerCase(Locale.ROOT);
            if (e.equals("*") || e.equals(normalized)) return true;
        }
        return false;
    }

    private static String stripSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private boolean authorized(HttpExchange exchange, String path) {
        String given = null;
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            given = header.substring(7).trim();
        } else if (path.equals(RestApi.PREFIX + "/events")) {
            // browsers cannot send headers with EventSource
            given = queryParam(exchange.getRequestURI().getRawQuery(), "token");
        }
        if (given == null) return false;
        String password = config.webPanelPassword;
        // never accept an empty password, even if the config was left in that state
        if (password == null || password.isBlank()) return false;
        return MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8), password.getBytes(StandardCharsets.UTF_8));
    }

    private static String queryParam(String rawQuery, String name) {
        if (rawQuery == null) return null;
        for (String part : rawQuery.split("&")) {
            if (part.startsWith(name + "=")) {
                try {
                    return URLDecoder.decode(part.substring(name.length() + 1), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private void command(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
            sendJson(exchange, 413, error("Too long"));
            return;
        }
        String line;
        try {
            line = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject().get("command").getAsString();
        } catch (Exception e) {
            sendJson(exchange, 400, error("Expected: {\"command\": \"...\"}"));
            return;
        }
        try {
            service.runCommand(line, "WebPanel");
        } catch (IllegalArgumentException e) {
            sendJson(exchange, 400, error("Empty command"));
            return;
        }
        JsonObject ok = new JsonObject();
        ok.addProperty("ok", true);
        sendJson(exchange, 200, ok);
    }

    /** State in the format the panel page expects. */
    private JsonObject panelState(long since) {
        JsonObject state = new JsonObject();
        state.addProperty("bot", service.botName());
        state.addProperty("ready", service.isReady());
        state.addProperty("status", service.dependencyStatus());

        PlayerState player = service.state();
        if (player.current() != null) {
            JsonObject now = track(player.current());
            now.addProperty("position", player.positionSec());
            state.add("current", now);
        }
        state.addProperty("paused", player.paused());
        state.addProperty("volume", player.volume());
        state.addProperty("repeat", player.repeat().name());
        state.addProperty("headBob", player.headBob());
        state.addProperty("prefix", config.commandPrefix);

        JsonArray queue = new JsonArray();
        List<TrackInfo> snapshot = player.queue();
        for (int i = 0; i < Math.min(snapshot.size(), 300); i++) queue.add(track(snapshot.get(i)));
        state.add("queue", queue);
        state.addProperty("queueSize", snapshot.size());

        JsonArray lib = new JsonArray();
        for (LibraryEntry e : service.library()) {
            JsonObject o = new JsonObject();
            o.addProperty("nr", e.position());
            o.addProperty("title", e.title());
            o.addProperty("duration", e.durationSec());
            o.addProperty("addedBy", e.addedBy());
            lib.add(o);
        }
        state.add("library", lib);

        JsonArray lines = new JsonArray();
        for (LogEntry entry : service.log(since)) lines.add(Json.log(entry));
        state.add("log", lines);
        return state;
    }

    private static JsonObject track(TrackInfo t) {
        JsonObject o = new JsonObject();
        o.addProperty("title", t.title());
        o.addProperty("duration", t.durationSec());
        o.addProperty("requestedBy", t.requestedBy());
        o.addProperty("local", t.local());
        if (t.url() != null) o.addProperty("url", t.url());
        return o;
    }

    private static long parseSince(String query) {
        if (query == null) return 0;
        for (String part : query.split("&")) {
            if (part.startsWith("since=")) {
                try {
                    return Long.parseLong(part.substring(6));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return 0;
    }

    private static JsonObject error(String message) {
        JsonObject o = new JsonObject();
        o.addProperty("error", message);
        return o;
    }

    private static void sendJson(HttpExchange exchange, int status, JsonObject json) throws IOException {
        send(exchange, status, "application/json; charset=utf-8", GSON.toJson(json).getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
