package de.musicbot.api;

import java.util.List;

/**
 * Result of {@link MusicBotApi#play} and {@link MusicBotApi#playLibrary}.
 *
 * @param added         the tracks added to the queue (or started), in order
 * @param found         number of tracks found; more than {@code added.size()} if the queue is full
 * @param playlistTitle name of the playlist the tracks come from, or {@code null}
 * @param wasPlaying    true if another track was playing before
 */
public record PlayResult(List<TrackInfo> added, int found, String playlistTitle, boolean wasPlaying) {

    public PlayResult {
        added = List.copyOf(added);
    }

    /** True if the queue was full, so not every track found was added. */
    public boolean queueFull() {
        return added.size() < found;
    }
}
