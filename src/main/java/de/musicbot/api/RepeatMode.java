package de.musicbot.api;

/** What happens when a track ends. */
public enum RepeatMode {
    /** Play the queue once. */
    OFF,
    /** Repeat the current track. */
    ONE,
    /** Add every finished or skipped track to the end of the queue again. */
    ALL
}
