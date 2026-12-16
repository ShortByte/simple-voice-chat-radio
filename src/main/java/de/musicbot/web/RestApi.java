package de.musicbot.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.HttpExchange;
import de.musicbot.MusicBotClient;
import de.musicbot.api.DownloadResult;
import de.musicbot.api.LibraryEntry;
import de.musicbot.api.LogEntry;
import de.musicbot.api.MusicBotApi;
import de.musicbot.api.MusicBotException;
import de.musicbot.api.MusicBotListener;
import de.musicbot.api.PlayMode;
import de.musicbot.api.PlayResult;
import de.musicbot.api.PlayerState;
import de.musicbot.api.RepeatMode;
import de.musicbot.api.TrackEndReason;
import de.musicbot.api.TrackInfo;
import de.musicbot.command.CommandHandler;
import de.musicbot.service.MusicBotService;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * REST API version 1 under {@code /api/v1}: JSON endpoints for everything the web panel can do, and a live event
 * stream. Authentication is done by {@link WebPanel}. See API.md for the reference.
 */
class RestApi {

    static final String PREFIX = "/api/v1";
    private static final int MAX_BODY = 16 * 1024;
    private static final int MAX_STREAMS = 16;
    private static final int STREAM_BUFFER = 500;
    private static final long PLAY_TIMEOUT_SEC = 120;
    private static final long DOWNLOAD_TIMEOUT_SEC = 60 * 60;
    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    /** Thrown by handlers to answer with an error status. */
    static final class HttpError extends RuntimeException {
        final int status;

        HttpError(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    @FunctionalInterface
    private interface Handler {
        JsonObject handle(Request request) throws Exception;
    }

    private record Route(String method, Handler handler) {
    }

    private final MusicBotService service;
    private final Map<String, Route> routes = new HashMap<>();
    private final AtomicInteger streams = new AtomicInteger();

    RestApi(MusicBotService service) {
        this.service = service;

        get("", r -> info());
        get("/state", r -> state());
        get("/queue", r -> {
            PlayerState s = service.state();
            JsonObject o = new JsonObject();
            o.add("current", Json.trackOrNull(s.current()));
            o.add("queue", Json.tracks(s.queue()));
            return o;
        });
        get("/library", r -> {
            String search = r.param("search");
            JsonObject o = new JsonObject();
            o.add("library", Json.entries(search == null || search.isBlank() ? service.library() : service.searchLibrary(search)));
            return o;
        });
        get("/log", r -> {
            JsonObject o = new JsonObject();
            o.add("log", Json.log(service.log(r.longParam("since", 0))));
            return o;
        });

        post("/play", r -> {
            CompletableFuture<PlayResult> future = service.play(r.string("query", true), r.mode(), r.bool("playlist", false), r.requester());
            return played(await(future, PLAY_TIMEOUT_SEC));
        });
        post("/skip", r -> {
            TrackInfo skipped = service.skip(r.integer("count", 1));
            if (skipped == null) throw nothingPlaying();
            return ok("skipped", Json.track(skipped));
        });
        post("/stop", r -> {
            service.stop();
            return ok();
        });
        post("/pause", r -> {
            if (!service.pause()) throw nothingPlaying();
            return ok();
        });
        post("/resume", r -> {
            if (!service.resume()) throw nothingPlaying();
            return ok();
        });
        post("/seek", r -> {
            JsonElement value = r.body().get("position");
            long seconds = value == null || value.isJsonNull() ? -1
                    : value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() ? value.getAsLong()
                    : CommandHandler.parseTime(value.getAsString());
            if (seconds < 0) throw new HttpError(400, "position must be seconds or \"mm:ss\"");
            if (!service.seek(seconds)) throw nothingPlaying();
            return ok();
        });
        post("/volume", r -> {
            service.setVolume(r.integer("volume", -1));
            return ok();
        });
        post("/repeat", r -> {
            service.setRepeat(repeat(r.string("mode", true)));
            return ok();
        });
        post("/shuffle", r -> {
            service.shuffle();
            return ok();
        });
        post("/headbob", r -> {
            JsonObject body = r.body();
            if (!body.has("enabled") && !body.has("strength")) throw new HttpError(400, "Expected \"enabled\" and/or \"strength\"");
            if (body.has("strength")) service.setHeadBobStrength(r.number("strength"));
            if (body.has("enabled")) service.setHeadBob(r.bool("enabled", true));
            return ok();
        });

        post("/queue/clear", r -> ok("removed", new JsonPrimitive(service.clearQueue())));
        post("/queue/remove", r -> {
            TrackInfo removed = service.removeFromQueue(r.integer("position", -1));
            if (removed == null) throw new HttpError(404, "No track at this queue position");
            return ok("removed", Json.track(removed));
        });
        post("/queue/move", r -> {
            TrackInfo moved = service.moveInQueue(r.integer("from", -1), r.integer("to", -1));
            if (moved == null) throw new HttpError(404, "No track at this queue position");
            return ok("moved", Json.track(moved));
        });

        post("/library/play", r -> {
            JsonObject body = r.body();
            List<Integer> positions = new ArrayList<>();
            if (r.bool("all", false)) {
                service.library().forEach(e -> positions.add(e.position()));
            } else if (body.has("positions")) {
                positions.addAll(r.integers("positions"));
            } else if (body.has("search")) {
                service.searchLibrary(r.string("search", true)).forEach(e -> positions.add(e.position()));
            } else {
                throw new HttpError(400, "Expected \"positions\", \"search\" or \"all\": true");
            }
            return played(service.playLibrary(positions, r.mode(), r.requester()));
        });
        post("/library/download", r -> {
            CompletableFuture<DownloadResult> future = service.download(r.string("query", false), r.requester());
            if (!r.bool("wait", false)) {
                future.whenComplete((result, error) -> {
                    if (error != null) service.log("Download failed: " + MusicBotService.cause(error).getMessage());
                });
                JsonObject o = ok();
                o.addProperty("pending", true);
                return o;
            }
            DownloadResult result = await(future, DOWNLOAD_TIMEOUT_SEC);
            JsonObject o = ok();
            o.add("saved", Json.entries(result.saved()));
            o.add("alreadySaved", Json.entries(result.alreadySaved()));
            JsonArray errors = new JsonArray();
            result.errors().forEach(errors::add);
            o.add("errors", errors);
            return o;
        });
        post("/library/remove", r -> {
            LibraryEntry removed = service.removeFromLibrary(r.integer("position", -1));
            if (removed == null) throw new HttpError(404, "No library entry at this position");
            return ok("removed", Json.entry(removed));
        });

        post("/group/join", r -> {
            service.joinGroup(r.string("name", true), r.string("password", false));
            return ok();
        });
        post("/group/leave", r -> {
            service.leaveGroup();
            return ok();
        });
        post("/command", r -> {
            service.runCommand(r.string("command", true), r.requester("API"));
            return ok();
        });
    }

    private void get(String path, Handler handler) {
        routes.put(PREFIX + path, new Route("GET", handler));
    }

    private void post(String path, Handler handler) {
        routes.put(PREFIX + path, new Route("POST", handler));
    }

    // ---------------------------------------------------------------- dispatch

    void handle(HttpExchange exchange, String path) throws IOException {
        if (path.endsWith("/") && path.length() > 1) path = path.substring(0, path.length() - 1);
        String method = exchange.getRequestMethod();
        if (path.equals(PREFIX + "/events")) {
            if (!method.equals("GET")) {
                send(exchange, 405, error("GET expected", null));
                return;
            }
            events(exchange);
            return;
        }
        Route route = routes.get(path);
        if (route == null) {
            send(exchange, 404, error("Unknown endpoint", null));
            return;
        }
        if (!route.method().equals(method)) {
            exchange.getResponseHeaders().set("Allow", route.method());
            send(exchange, 405, error(route.method() + " expected", null));
            return;
        }
        int status = 200;
        JsonObject response;
        try {
            response = route.handler().handle(new Request(exchange));
        } catch (Throwable t) {
            Throwable cause = MusicBotService.cause(t instanceof ExecutionException && t.getCause() != null ? t.getCause() : t);
            if (cause instanceof HttpError e) {
                status = e.status;
                response = error(e.getMessage(), null);
            } else if (cause instanceof MusicBotException e) {
                status = switch (e.reason()) {
                    case NOT_READY -> 503;
                    case INVALID -> 400;
                    case NOT_FOUND -> 404;
                    case NOTHING_PLAYING, QUEUE_FULL -> 409;
                    case FAILED -> 502;
                };
                response = error(e.getMessage(), e.reason().name());
            } else if (cause instanceof IllegalArgumentException e) {
                status = 400;
                response = error(e.getMessage(), MusicBotException.Reason.INVALID.name());
            } else if (cause instanceof TimeoutException) {
                status = 202;
                response = ok();
                response.addProperty("pending", true);
            } else {
                MusicBotClient.LOGGER.warn("REST API request {} failed", path, cause);
                status = 500;
                response = error("Internal error: " + cause, null);
            }
        }
        send(exchange, status, response);
    }

    // ---------------------------------------------------------------- event stream

    /** Server-Sent Events: {@code state}, {@code trackStart}, {@code trackEnd}, {@code library} and {@code log}. */
    private void events(HttpExchange exchange) throws IOException {
        if (streams.incrementAndGet() > MAX_STREAMS) {
            streams.decrementAndGet();
            send(exchange, 503, error("Too many event streams", null));
            return;
        }
        BlockingQueue<String> queue = new LinkedBlockingQueue<>(STREAM_BUFFER);
        AtomicBoolean overflow = new AtomicBoolean();
        MusicBotListener listener = new MusicBotListener() {
            private void push(String event, JsonObject data) {
                // a client that does not read is dropped instead of filling the memory
                if (!queue.offer(frame(event, data))) overflow.set(true);
            }

            @Override
            public void onTrackStart(TrackInfo track) {
                push("trackStart", Json.track(track));
            }

            @Override
            public void onTrackEnd(TrackInfo track, TrackEndReason reason) {
                JsonObject o = new JsonObject();
                o.add("track", Json.track(track));
                o.addProperty("reason", reason.name());
                push("trackEnd", o);
            }

            @Override
            public void onStateChange(PlayerState state) {
                push("state", Json.state(service, state));
            }

            @Override
            public void onLibraryChange(List<LibraryEntry> library) {
                JsonObject o = new JsonObject();
                o.add("library", Json.entries(library));
                push("library", o);
            }

            @Override
            public void onLog(LogEntry entry) {
                push("log", Json.log(entry));
            }
        };
        try {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
            exchange.sendResponseHeaders(200, 0);
            OutputStream out = exchange.getResponseBody();
            service.addListener(listener);
            write(out, "retry: 3000\n\n" + frame("state", state()));
            while (!overflow.get()) {
                String frame = queue.poll(15, TimeUnit.SECONDS);
                write(out, frame == null ? ": ping\n\n" : frame);
            }
        } catch (IOException | InterruptedException e) {
            // client gone or server stopping
        } finally {
            service.removeListener(listener);
            streams.decrementAndGet();
        }
    }

    private static String frame(String event, JsonObject data) {
        return "event: " + event + "\ndata: " + GSON.toJson(data) + "\n\n";
    }

    private static void write(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    // ---------------------------------------------------------------- responses

    private JsonObject info() {
        JsonObject o = new JsonObject();
        o.addProperty("name", "Voice Chat Music Bot");
        o.addProperty("apiVersion", MusicBotApi.API_VERSION);
        o.addProperty("modVersion", modVersion());
        o.addProperty("bot", service.botName());
        return o;
    }

    private static String modVersion() {
        try {
            return FabricLoader.getInstance().getModContainer(MusicBotClient.MOD_ID)
                    .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private JsonObject state() {
        return Json.state(service, service.state());
    }

    private JsonObject ok() {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        o.add("state", state());
        return o;
    }

    private JsonObject ok(String key, JsonElement value) {
        JsonObject o = ok();
        o.add(key, value);
        return o;
    }

    private JsonObject played(PlayResult result) {
        JsonObject o = ok();
        o.add("result", Json.playResult(result));
        return o;
    }

    private static HttpError nothingPlaying() {
        return new HttpError(409, "Nothing is playing");
    }

    private static RepeatMode repeat(String mode) {
        return switch (mode.toLowerCase(Locale.ROOT)) {
            case "off" -> RepeatMode.OFF;
            case "one", "track" -> RepeatMode.ONE;
            case "all", "queue" -> RepeatMode.ALL;
            default -> throw new HttpError(400, "mode must be off, one or all");
        };
    }

    private static <T> T await(CompletableFuture<T> future, long timeoutSec) throws Exception {
        try {
            return future.get(timeoutSec, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        }
    }

    private static JsonObject error(String message, String reason) {
        JsonObject o = new JsonObject();
        o.addProperty("error", message);
        if (reason != null) o.addProperty("reason", reason);
        return o;
    }

    static void send(HttpExchange exchange, int status, JsonObject json) throws IOException {
        byte[] body = GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    // ---------------------------------------------------------------- requests

    /** Query parameters and JSON body of a request, with typed getters that answer 400 on bad input. */
    private static final class Request {
        private final HttpExchange exchange;
        private Map<String, String> params;
        private JsonObject body;

        Request(HttpExchange exchange) {
            this.exchange = exchange;
        }

        String param(String name) {
            if (params == null) params = parseQuery(exchange.getRequestURI().getRawQuery());
            return params.get(name);
        }

        long longParam(String name, long fallback) {
            String value = param(name);
            if (value == null) return fallback;
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException e) {
                throw new HttpError(400, name + " must be a number");
            }
        }

        JsonObject body() throws IOException {
            if (body != null) return body;
            byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
            if (bytes.length > MAX_BODY) throw new HttpError(413, "Request body too large");
            String text = new String(bytes, StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) return body = new JsonObject();
            try {
                JsonElement json = JsonParser.parseString(text);
                if (!json.isJsonObject()) throw new HttpError(400, "Expected a JSON object");
                return body = json.getAsJsonObject();
            } catch (JsonParseException e) {
                throw new HttpError(400, "Invalid JSON");
            }
        }

        private JsonPrimitive primitive(String name) throws IOException {
            JsonElement value = body().get(name);
            if (value == null || value.isJsonNull()) return null;
            if (!value.isJsonPrimitive()) throw new HttpError(400, name + " has the wrong type");
            return value.getAsJsonPrimitive();
        }

        String string(String name, boolean required) throws IOException {
            JsonPrimitive value = primitive(name);
            if (value == null || !value.isString() || value.getAsString().isBlank()) {
                if (value != null && !value.isString()) throw new HttpError(400, name + " must be a string");
                if (required) throw new HttpError(400, "Missing \"" + name + "\"");
                return null;
            }
            return value.getAsString().trim();
        }

        boolean bool(String name, boolean fallback) throws IOException {
            JsonPrimitive value = primitive(name);
            if (value == null) return fallback;
            if (!value.isBoolean()) throw new HttpError(400, name + " must be true or false");
            return value.getAsBoolean();
        }

        int integer(String name, int fallback) throws IOException {
            JsonPrimitive value = primitive(name);
            if (value == null) {
                if (fallback < 0) throw new HttpError(400, "Missing \"" + name + "\"");
                return fallback;
            }
            if (!value.isNumber() || value.getAsDouble() != Math.rint(value.getAsDouble())) throw new HttpError(400, name + " must be a whole number");
            return value.getAsInt();
        }

        float number(String name) throws IOException {
            JsonPrimitive value = primitive(name);
            if (value == null || !value.isNumber()) throw new HttpError(400, name + " must be a number");
            return value.getAsFloat();
        }

        List<Integer> integers(String name) throws IOException {
            JsonElement value = body().get(name);
            if (value == null || !value.isJsonArray()) throw new HttpError(400, name + " must be an array of numbers");
            List<Integer> result = new ArrayList<>();
            for (JsonElement e : value.getAsJsonArray()) {
                if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) throw new HttpError(400, name + " must be an array of numbers");
                result.add(e.getAsInt());
            }
            return result;
        }

        PlayMode mode() throws IOException {
            String mode = string("mode", false);
            if (mode == null) return PlayMode.QUEUE;
            return switch (mode.toLowerCase(Locale.ROOT)) {
                case "queue" -> PlayMode.QUEUE;
                case "next" -> PlayMode.NEXT;
                case "now" -> PlayMode.NOW;
                default -> throw new HttpError(400, "mode must be queue, next or now");
            };
        }

        String requester() throws IOException {
            return requester("API");
        }

        String requester(String fallback) throws IOException {
            String name = string("requestedBy", false);
            if (name == null) return fallback;
            if (name.length() > 32 || name.chars().anyMatch(c -> c < 32)) throw new HttpError(400, "requestedBy must be at most 32 characters");
            return name;
        }

        private static Map<String, String> parseQuery(String query) {
            Map<String, String> result = new HashMap<>();
            if (query == null) return result;
            for (String part : query.split("&")) {
                int eq = part.indexOf('=');
                String key = URLDecoder.decode(eq < 0 ? part : part.substring(0, eq), StandardCharsets.UTF_8);
                String value = eq < 0 ? "" : URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
                result.putIfAbsent(key, value);
            }
            return result;
        }
    }
}
