package de.musicbot.api;

/**
 * A track in the queue or the one playing.
 *
 * @param title       display title
 * @param url         page URL, {@code null} for local files and library tracks (their path is not exposed)
 * @param durationSec duration in seconds, -1 if unknown (e.g. livestreams)
 * @param local       true for local files and tracks played from the library
 * @param requestedBy name of whoever requested it
 */
public record TrackInfo(String title, String url, long durationSec, boolean local, String requestedBy) {
}
