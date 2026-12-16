package de.musicbot.api;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Controls the music bot from other mods. Everything the web panel can do is available here.
 * <p>
 * Get it with {@link MusicBot#api()}, or with the {@code musicbot} entrypoint ({@link MusicBotEntrypoint}) as soon as
 * it is ready. The mod is client-side only, so this API exists only on the client of the bot account.
 * <p>
 * All methods are thread-safe and may be called from any thread. Actions have owner rights: they ignore the
 * owner/member lists of the config. Methods that load something from the internet return a
 * {@link CompletableFuture}; on failure it completes with a {@link MusicBotException}.
 */
public interface MusicBotApi {

    /** Version of this API. Raised when methods are added; existing methods keep working. */
    int API_VERSION = 1;

    // ---------------------------------------------------------------- state

    /** Name of the bot account. */
    String botName();

    /** True once yt-dlp, ffmpeg and Deno are ready. Playing and downloading need this. */
    boolean isReady();

    /** Human readable state of yt-dlp, ffmpeg and Deno, e.g. "Downloading ffmpeg..." */
    String dependencyStatus();

    /** The player: current track, position, queue, volume, repeat and head bob. */
    PlayerState state();

    /** All songs in the library. */
    List<LibraryEntry> library();

    /** Library entries whose title contains all words of {@code query}, ignoring case. */
    List<LibraryEntry> searchLibrary(String query);

    /** Log lines with an id greater than {@code sinceId}; 0 returns the whole log (the last 200 lines). */
    List<LogEntry> log(long sinceId);

    // ---------------------------------------------------------------- playing

    /**
     * Searches or loads a link and adds the result to the queue, like the {@code play} command.
     *
     * @param query         URL, search text (optionally with a {@code yt:}/{@code sc:} prefix) or an absolute file path
     * @param mode          where the tracks go
     * @param wholePlaylist for a link to a video inside a playlist: load the whole playlist (like {@code playlist})
     * @param requestedBy   name shown as requester, e.g. the name of your mod or a player
     */
    CompletableFuture<PlayResult> play(String query, PlayMode mode, boolean wholePlaylist, String requestedBy);

    /** {@link #play(String, PlayMode, boolean, String)} at the end of the queue, requested by "API". */
    default CompletableFuture<PlayResult> play(String query) {
        return play(query, PlayMode.QUEUE, false, "API");
    }

    /**
     * Adds songs from the library to the queue.
     *
     * @param positions 1-based library positions, see {@link LibraryEntry#position()}
     * @throws MusicBotException if none of the positions exists, or the tools are not ready
     */
    PlayResult playLibrary(List<Integer> positions, PlayMode mode, String requestedBy);

    /**
     * Skips the current track and the next {@code count - 1} queued ones.
     *
     * @return the track that was playing, or {@code null} if nothing was playing
     */
    TrackInfo skip(int count);

    /** Stops playback and clears the queue. */
    void stop();

    /** @return false if nothing is playing */
    boolean pause();

    /** @return false if nothing is playing */
    boolean resume();

    /**
     * Jumps to a position in the current track.
     *
     * @return false if nothing is playing
     */
    boolean seek(long seconds);

    /**
     * Sets and saves the volume.
     *
     * @param volume 0-200 percent
     * @throws IllegalArgumentException if out of range
     */
    void setVolume(int volume);

    void setRepeat(RepeatMode mode);

    // ---------------------------------------------------------------- queue

    void shuffle();

    /** @return number of removed tracks */
    int clearQueue();

    /**
     * @param position 1-based queue position
     * @return the removed track, or {@code null} if the position does not exist
     */
    TrackInfo removeFromQueue(int position);

    /**
     * Moves a track to another queue position (both 1-based).
     *
     * @return the moved track, or {@code null} if a position does not exist
     */
    TrackInfo moveInQueue(int from, int to);

    // ---------------------------------------------------------------- library

    /**
     * Downloads songs into the library, like the {@code download} command. Completes when all downloads are done.
     *
     * @param query URL or search text; {@code null} or empty saves the current track
     */
    CompletableFuture<DownloadResult> download(String query, String requestedBy);

    /**
     * Deletes a song from the library, including its file.
     *
     * @return the deleted entry, or {@code null} if the position does not exist
     */
    LibraryEntry removeFromLibrary(int position);

    // ---------------------------------------------------------------- voice chat and more

    /**
     * Joins a Simple Voice Chat group.
     *
     * @param password {@code null} for groups without a password
     * @throws IllegalArgumentException if name or password are empty, too long or contain quotes or backslashes
     */
    void joinGroup(String name, String password);

    /** Leaves the current voice chat group. */
    void leaveGroup();

    /** Turns nodding to the beat on or off and saves it. */
    void setHeadBob(boolean enabled);

    /**
     * Sets how far the bot nods and turns head bobbing on.
     *
     * @param degrees 1-45
     * @throws IllegalArgumentException if out of range
     */
    void setHeadBobStrength(float degrees);

    /**
     * Runs a bot command like {@code "queue"} or {@code "play never gonna give you up"} with owner rights,
     * as if typed in the web panel. The prefix is optional. The replies go to the {@linkplain #log log}.
     */
    void runCommand(String command);

    // ---------------------------------------------------------------- events

    void addListener(MusicBotListener listener);

    void removeListener(MusicBotListener listener);
}
