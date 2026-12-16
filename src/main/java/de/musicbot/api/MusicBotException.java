package de.musicbot.api;

/**
 * An action could not be done. The message is meant for users, e.g. "No results for ...".
 * Futures returned by the API complete exceptionally with this exception (wrapped in a
 * {@link java.util.concurrent.CompletionException} when you call {@code join()}).
 */
public class MusicBotException extends RuntimeException {

    public enum Reason {
        /** yt-dlp, ffmpeg or Deno are not installed yet (or failed to install). */
        NOT_READY,
        /** An argument is missing or invalid. */
        INVALID,
        /** Nothing found for a search, or a queue/library position that does not exist. */
        NOT_FOUND,
        /** Nothing is playing. */
        NOTHING_PLAYING,
        /** The queue is full. */
        QUEUE_FULL,
        /** Loading or downloading failed. */
        FAILED
    }

    private final Reason reason;

    public MusicBotException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
