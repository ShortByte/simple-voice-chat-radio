package de.musicbot.api;

import java.util.List;

/**
 * Receives events of the bot. Register with {@link MusicBotApi#addListener}.
 * <p>
 * All methods are called one after another on the thread {@code musicbot-events}, never on the Minecraft client
 * thread. Use {@code Minecraft.getInstance().execute(...)} to touch the game. Keep them fast: slow listeners delay
 * every later event.
 */
public interface MusicBotListener {

    /** A track started playing (also again with {@link RepeatMode#ONE}). */
    default void onTrackStart(TrackInfo track) {
    }

    /** A track stopped playing. */
    default void onTrackEnd(TrackInfo track, TrackEndReason reason) {
    }

    /**
     * Something in the player changed: track, queue, pause, volume, repeat, seek or head bob.
     * Changes in quick succession are combined into one call with the newest state.
     */
    default void onStateChange(PlayerState state) {
    }

    /** A song was saved into or deleted from the library. */
    default void onLibraryChange(List<LibraryEntry> library) {
    }

    /** A new line in the bot log (replies of the bot, commands from the web panel and the API). */
    default void onLog(LogEntry entry) {
    }
}
