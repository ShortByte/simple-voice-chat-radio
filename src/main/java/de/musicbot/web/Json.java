package de.musicbot.web;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import de.musicbot.api.LibraryEntry;
import de.musicbot.api.LogEntry;
import de.musicbot.api.PlayResult;
import de.musicbot.api.PlayerState;
import de.musicbot.api.TrackInfo;
import de.musicbot.service.MusicBotService;

import java.util.List;

/** JSON shapes of the REST API (version 1). */
final class Json {

    private Json() {
    }

    static JsonObject track(TrackInfo t) {
        JsonObject o = new JsonObject();
        o.addProperty("title", t.title());
        o.addProperty("url", t.url());
        o.addProperty("duration", t.durationSec());
        o.addProperty("local", t.local());
        o.addProperty("requestedBy", t.requestedBy());
        return o;
    }

    static JsonObject trackOrNull(TrackInfo t) {
        return t == null ? null : track(t);
    }

    static JsonArray tracks(List<TrackInfo> tracks) {
        JsonArray a = new JsonArray();
        tracks.forEach(t -> a.add(track(t)));
        return a;
    }

    static JsonObject entry(LibraryEntry e) {
        JsonObject o = new JsonObject();
        o.addProperty("position", e.position());
        o.addProperty("title", e.title());
        o.addProperty("url", e.url());
        o.addProperty("duration", e.durationSec());
        o.addProperty("addedBy", e.addedBy());
        o.addProperty("addedAt", e.addedAt());
        return o;
    }

    static JsonArray entries(List<LibraryEntry> entries) {
        JsonArray a = new JsonArray();
        entries.forEach(e -> a.add(entry(e)));
        return a;
    }

    static JsonObject log(LogEntry e) {
        JsonObject o = new JsonObject();
        o.addProperty("id", e.id());
        o.addProperty("time", e.time());
        o.addProperty("text", e.text());
        return o;
    }

    static JsonArray log(List<LogEntry> entries) {
        JsonArray a = new JsonArray();
        entries.forEach(e -> a.add(log(e)));
        return a;
    }

    /** Player state plus bot name and tool status. */
    static JsonObject state(MusicBotService service, PlayerState s) {
        JsonObject o = new JsonObject();
        o.addProperty("bot", service.botName());
        o.addProperty("ready", service.isReady());
        o.addProperty("status", service.dependencyStatus());
        if (s.current() == null) {
            o.add("current", JsonNull.INSTANCE);
        } else {
            JsonObject current = track(s.current());
            current.addProperty("position", s.positionSec());
            o.add("current", current);
        }
        o.addProperty("position", s.positionSec());
        o.addProperty("paused", s.paused());
        o.addProperty("volume", s.volume());
        o.addProperty("repeat", s.repeat().name());
        o.addProperty("headBob", s.headBob());
        o.addProperty("headBobStrength", s.headBobStrength());
        o.add("queue", tracks(s.queue()));
        o.addProperty("queueSize", s.queue().size());
        o.addProperty("queueDuration", s.queue().stream().mapToLong(t -> Math.max(0, t.durationSec())).sum());
        o.addProperty("time", System.currentTimeMillis());
        return o;
    }

    static JsonObject playResult(PlayResult r) {
        JsonObject o = new JsonObject();
        o.add("added", tracks(r.added()));
        o.addProperty("found", r.found());
        o.addProperty("playlistTitle", r.playlistTitle());
        o.addProperty("wasPlaying", r.wasPlaying());
        o.addProperty("queueFull", r.queueFull());
        return o;
    }
}
