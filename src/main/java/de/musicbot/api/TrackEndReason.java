package de.musicbot.api;

/** Why a track stopped playing. */
public enum TrackEndReason {
    /** Played to the end. */
    FINISHED,
    /** Skipped, also by {@link PlayMode#NOW}. */
    SKIPPED,
    /** Playback was stopped, e.g. by {@code stop} or when the bot left the server. */
    STOPPED,
    /** yt-dlp or ffmpeg failed. */
    ERROR
}
