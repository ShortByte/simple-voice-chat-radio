package de.musicbot.api;

import java.util.List;

/**
 * Snapshot of the player.
 *
 * @param current         the track playing, or {@code null}
 * @param positionSec     playback position of {@code current} in seconds
 * @param paused          true while paused
 * @param volume          volume in percent (0-200)
 * @param repeat          repeat mode
 * @param queue           the queued tracks, without {@code current}
 * @param headBob         true if the bot nods to the beat
 * @param headBobStrength how far it nods, in degrees (1-45)
 */
public record PlayerState(TrackInfo current, long positionSec, boolean paused, int volume, RepeatMode repeat,
                          List<TrackInfo> queue, boolean headBob, float headBobStrength) {

    public PlayerState {
        queue = List.copyOf(queue);
    }

    /** True if a track is loaded, even if it is paused. */
    public boolean playing() {
        return current != null;
    }
}
