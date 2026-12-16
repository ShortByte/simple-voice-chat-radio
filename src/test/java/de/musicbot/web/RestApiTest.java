package de.musicbot.web;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.musicbot.api.MusicBotListener;
import de.musicbot.api.PlayerState;
import de.musicbot.api.RepeatMode;
import de.musicbot.audio.MusicPlayer;
import de.musicbot.command.ChatSender;
import de.musicbot.command.CommandHandler;
import de.musicbot.config.BotConfig;
import de.musicbot.deps.DependencyManager;
import de.musicbot.library.Library;
import de.musicbot.service.MusicBotService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class RestApiTest {

    private static final String PW = "testpw";

    @TempDir
    Path dir;

    private BotConfig config;
    private MusicBotService service;
    private WebPanel panel;
    private String base;
    private final List<String> gameCommands = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeEach
    void start() throws Exception {
        config = new BotConfig();
        config.webPanelBind = "127.0.0.1";
        try (ServerSocket socket = new ServerSocket(0)) {
            config.webPanelPort = socket.getLocalPort();
        }
        config.webPanelPassword = PW;
        config.webApiCorsOrigins = List.of("http://localhost:3000");
        DependencyManager deps = new DependencyManager(config, dir.resolve("bin"));
        MusicPlayer player = new MusicPlayer(config, deps);
        Library library = new Library(dir.resolve("library"));
        ChatSender chat = new ChatSender(config);
        service = new MusicBotService(config, player, library, deps, () -> "TestBot", Runnable::run, gameCommands::add);
        new CommandHandler(config, player, chat, library, service);
        chat.setWebLog(service::log);
        panel = new WebPanel(config, service);
        panel.start();
        base = "http://127.0.0.1:" + config.webPanelPort;
    }

    @AfterEach
    void stop() {
        panel.stop();
        service.shutdown();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).header("Authorization", "Bearer " + PW).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).header("Authorization", "Bearer " + PW)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject json(HttpResponse<String> res) {
        return JsonParser.parseString(res.body()).getAsJsonObject();
    }

    @Test
    void infoAndState() throws Exception {
        JsonObject info = json(get("/api/v1"));
        assertEquals(1, info.get("apiVersion").getAsInt());
        assertEquals("TestBot", info.get("bot").getAsString());

        JsonObject state = json(get("/api/v1/state"));
        assertTrue(state.get("current").isJsonNull());
        assertEquals("OFF", state.get("repeat").getAsString());
        assertEquals(0, state.getAsJsonArray("queue").size());
        assertFalse(state.get("ready").getAsBoolean());
        assertEquals(0, json(get("/api/v1/library")).getAsJsonArray("library").size());
        assertTrue(json(get("/api/v1/queue")).get("current").isJsonNull());
    }

    @Test
    void actionsChangeState() throws Exception {
        HttpResponse<String> res = post("/api/v1/volume", "{\"volume\": 80}");
        assertEquals(200, res.statusCode(), res.body());
        assertEquals(80, json(res).getAsJsonObject("state").get("volume").getAsInt());

        assertEquals("ALL", json(post("/api/v1/repeat", "{\"mode\": \"all\"}")).getAsJsonObject("state").get("repeat").getAsString());
        JsonObject bob = json(post("/api/v1/headbob", "{\"enabled\": true, \"strength\": 20}")).getAsJsonObject("state");
        assertTrue(bob.get("headBob").getAsBoolean());
        assertEquals(20, bob.get("headBobStrength").getAsInt());

        PlayerState state = service.state();
        assertEquals(80, state.volume());
        assertEquals(RepeatMode.ALL, state.repeat());
    }

    @Test
    void reportsErrors() throws Exception {
        assertEquals(400, post("/api/v1/volume", "{\"volume\": 300}").statusCode());
        assertEquals(400, post("/api/v1/volume", "{}").statusCode());
        assertEquals(400, post("/api/v1/volume", "{\"volume\": \"loud\"}").statusCode());
        assertEquals(400, post("/api/v1/repeat", "{\"mode\": \"sometimes\"}").statusCode());
        assertEquals(400, post("/api/v1/seek", "{\"position\": \"abc\"}").statusCode());
        assertEquals(400, post("/api/v1/play", "not json").statusCode());
        assertEquals(400, post("/api/v1/play", "{}").statusCode());
        assertEquals(409, post("/api/v1/pause", "").statusCode());
        assertEquals(409, post("/api/v1/skip", "").statusCode());
        assertEquals(409, post("/api/v1/seek", "{\"position\": \"1:30\"}").statusCode());
        assertEquals(404, post("/api/v1/queue/remove", "{\"position\": 1}").statusCode());
        assertEquals(404, post("/api/v1/library/remove", "{\"position\": 1}").statusCode());
        assertEquals(404, get("/api/v1/nothing").statusCode());
        assertEquals(405, get("/api/v1/stop").statusCode());
        assertEquals(405, post("/api/v1/state", "").statusCode());

        HttpResponse<String> play = post("/api/v1/play", "{\"query\": \"some song\"}");
        assertEquals(503, play.statusCode());
        assertEquals("NOT_READY", json(play).get("reason").getAsString());
    }

    @Test
    void groupsAndCommands() throws Exception {
        assertEquals(200, post("/api/v1/group/join", "{\"name\": \"Music\", \"password\": \"secret\"}").statusCode());
        assertEquals(400, post("/api/v1/group/join", "{\"name\": \"bad\\\"name\"}").statusCode());
        assertEquals(200, post("/api/v1/group/leave", "").statusCode());
        assertEquals(List.of("voicechat join \"Music\" \"secret\"", "voicechat leave"), gameCommands);

        assertEquals(200, post("/api/v1/command", "{\"command\": \"!volume 70\"}").statusCode());
        assertEquals(70, service.state().volume());
        String log = json(get("/api/v1/log")).getAsJsonArray("log").toString();
        assertTrue(log.contains("> volume 70"), log);
        assertTrue(log.contains("Volume: 70%"), log);
    }

    @Test
    void rejectsWrongPassword() throws Exception {
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/state")).header("Authorization", "Bearer nope").build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, res.statusCode());
        HttpResponse<String> query = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/state?token=" + PW)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, query.statusCode(), "the token parameter only works for the event stream");
    }

    @Test
    void corsPreflight() throws Exception {
        HttpResponse<String> allowed = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/play"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).header("Origin", "http://localhost:3000").build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(204, allowed.statusCode());
        assertEquals("http://localhost:3000", allowed.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
        assertTrue(allowed.headers().firstValue("Access-Control-Allow-Headers").orElse("").contains("Authorization"));

        HttpResponse<String> denied = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/play"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).header("Origin", "http://evil.example").build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, denied.statusCode());
        assertTrue(denied.headers().firstValue("Access-Control-Allow-Origin").isEmpty());

        assertTrue(WebPanel.originAllowed(List.of("http://LOCALHOST:3000/"), "http://localhost:3000"));
        assertTrue(WebPanel.originAllowed(List.of("*"), "https://example.com"));
        assertFalse(WebPanel.originAllowed(List.of(), "https://example.com"));
    }

    @Test
    void eventStream() throws Exception {
        HttpResponse<InputStream> res = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/events?token=" + PW)).build(),
                HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, res.statusCode());
        assertTrue(res.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"));
        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(res.body(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) lines.add(line);
            } catch (Exception ignored) {
            }
        });
        try {
            assertEquals("state", nextEvent(lines).getFirst());
            service.setVolume(42);
            List<String> event = nextEvent(lines);
            assertEquals("state", event.getFirst());
            assertEquals(42, JsonParser.parseString(event.get(1)).getAsJsonObject().get("volume").getAsInt());

            service.log("hello");
            event = nextEvent(lines);
            assertEquals("log", event.getFirst());
            assertEquals("hello", JsonParser.parseString(event.get(1)).getAsJsonObject().get("text").getAsString());
        } finally {
            reader.interrupt();
            res.body().close();
        }
    }

    /** @return event name and data of the next event */
    private static List<String> nextEvent(BlockingQueue<String> lines) throws InterruptedException {
        String event = null;
        while (true) {
            String line = lines.poll(5, TimeUnit.SECONDS);
            assertNotNull(line, "no event received");
            if (line.startsWith("event: ")) event = line.substring(7);
            if (line.startsWith("data: ") && event != null) return List.of(event, line.substring(6));
        }
    }

    @Test
    void javaListenersReceiveEvents() throws Exception {
        BlockingQueue<PlayerState> states = new LinkedBlockingQueue<>();
        MusicBotListener listener = new MusicBotListener() {
            @Override
            public void onStateChange(PlayerState state) {
                states.add(state);
            }
        };
        service.addListener(listener);
        service.setRepeat(RepeatMode.ONE);
        PlayerState state = states.poll(5, TimeUnit.SECONDS);
        assertNotNull(state);
        assertEquals(RepeatMode.ONE, state.repeat());

        service.removeListener(listener);
        service.setRepeat(RepeatMode.OFF);
        assertNull(states.poll(300, TimeUnit.MILLISECONDS));
    }
}
