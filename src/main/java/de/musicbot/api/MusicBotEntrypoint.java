package de.musicbot.api;

/**
 * Entrypoint that is called once the music bot is ready. Register it in your {@code fabric.mod.json}:
 * <pre>{@code
 * "entrypoints": {
 *   "musicbot": ["com.example.MyMusicBotIntegration"]
 * }
 * }</pre>
 * It is only called if the music bot is installed, so your mod can use it as an optional dependency.
 */
@FunctionalInterface
public interface MusicBotEntrypoint {

    /** Called on the client thread while the game starts. */
    void onMusicBotReady(MusicBotApi api);
}
