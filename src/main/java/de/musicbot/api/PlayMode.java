package de.musicbot.api;

/** Where new tracks go in the queue. */
public enum PlayMode {
    /** At the end of the queue (like {@code play}). */
    QUEUE,
    /** At the start of the queue, after the current track (like {@code playnext}). */
    NEXT,
    /** Replace the current track right away (like {@code playnow}). */
    NOW
}
