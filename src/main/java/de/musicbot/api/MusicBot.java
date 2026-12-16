package de.musicbot.api;

import java.util.Optional;

/** Access to the {@link MusicBotApi}. */
public final class MusicBot {

    private static volatile MusicBotApi api;

    private MusicBot() {
    }

    /**
     * @throws IllegalStateException if the music bot has not started yet. Mod initializers run in no fixed order:
     *                               use the {@code musicbot} entrypoint ({@link MusicBotEntrypoint}) to be called
     *                               when it is ready.
     */
    public static MusicBotApi api() {
        MusicBotApi current = api;
        if (current == null) throw new IllegalStateException("The music bot is not initialized yet");
        return current;
    }

    /** The API, or empty if the music bot has not started yet. */
    public static Optional<MusicBotApi> find() {
        return Optional.ofNullable(api);
    }

    /** Internal: called once by the music bot itself. */
    public static void init(MusicBotApi instance) {
        if (api != null) throw new IllegalStateException("Already initialized");
        api = instance;
    }
}
