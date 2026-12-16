package de.musicbot.service;

import de.musicbot.MusicBotClient;
import de.musicbot.api.DownloadResult;
import de.musicbot.api.LibraryEntry;
import de.musicbot.api.LogEntry;
import de.musicbot.api.MusicBotApi;
import de.musicbot.api.MusicBotException;
import de.musicbot.api.MusicBotException.Reason;
import de.musicbot.api.MusicBotListener;
import de.musicbot.api.PlayMode;
import de.musicbot.api.PlayResult;
import de.musicbot.api.PlayerState;
import de.musicbot.api.RepeatMode;
import de.musicbot.api.TrackEndReason;
import de.musicbot.api.TrackInfo;
import de.musicbot.audio.MusicPlayer;
import de.musicbot.audio.Track;
import de.musicbot.audio.TrackResolver;
import de.musicbot.command.CommandHandler;
import de.musicbot.command.CommandSender;
import de.musicbot.config.BotConfig;
import de.musicbot.deps.DependencyManager;
import de.musicbot.library.Library;
import de.musicbot.library.LibraryDownloader;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Everything the bot can do, used by the chat commands, the web panel, the REST API and other mods
 * (as {@link MusicBotApi}). Thread-safe.
 */
public class MusicBotService implements MusicBotApi {

    private static final int MAX_LOG = 200;

    private final BotConfig config;
    private final MusicPlayer player;
    private final Library library;
    private final DependencyManager deps;
    private final TrackResolver resolver;
    private final LibraryDownloader downloader;
    private final Supplier<String> botName;
    private final Executor clientThread;
    private final Consumer<String> gameCommands;
    private final ExecutorService resolveExecutor = Executors.newFixedThreadPool(2, r -> Thread.ofPlatform().daemon().name("musicbot-resolver").unstarted(r));
    private final ExecutorService events = Executors.newSingleThreadExecutor(r -> Thread.ofPlatform().daemon().name("musicbot-events").unstarted(r));
    private final List<MusicBotListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean statePending = new AtomicBoolean();
    private final AtomicBoolean libraryPending = new AtomicBoolean();
    private final Deque<LogEntry> log = new ArrayDeque<>();
    private long logId;
    private volatile CommandHandler commands;

    /**
     * @param botName      name of the bot account
     * @param clientThread runs tasks on the Minecraft client thread
     * @param gameCommands sends a command (without slash) to the server; called on the client thread
     */
    public MusicBotService(BotConfig config, MusicPlayer player, Library library, DependencyManager deps,
                           Supplier<String> botName, Executor clientThread, Consumer<String> gameCommands) {
        this.config = config;
        this.player = player;
        this.library = library;
        this.deps = deps;
        this.botName = botName;
        this.clientThread = clientThread;
        this.gameCommands = gameCommands;
        this.resolver = new TrackResolver(config, deps);
        this.downloader = new LibraryDownloader(config, deps, library);
        player.setListener(new MusicPlayer.Listener() {
            @Override
            public void trackStarted(Track track) {
                TrackInfo info = info(track);
                fire(l -> l.onTrackStart(info));
            }

            @Override
            public void trackEnded(Track track, TrackEndReason reason) {
                TrackInfo info = info(track);
                fire(l -> l.onTrackEnd(info, reason));
            }

            @Override
            public void changed() {
                stateChanged();
            }
        });
        library.setChangeListener(() -> {
            if (!libraryPending.compareAndSet(false, true)) return;
            submit(() -> {
                libraryPending.set(false);
                List<LibraryEntry> entries = library();
                listeners.forEach(l -> safely(() -> l.onLibraryChange(entries)));
            });
        });
    }

    /** The command handler for {@link #runCommand}; set once after construction. */
    public void setCommandHandler(CommandHandler commands) {
        this.commands = commands;
    }

    /** Number of library downloads waiting or running. */
    public int pendingDownloads() {
        return downloader.pending();
    }

    public DependencyManager deps() {
        return deps;
    }

    // ---------------------------------------------------------------- state

    @Override
    public String botName() {
        return botName.get();
    }

    @Override
    public boolean isReady() {
        return deps.isReady();
    }

    @Override
    public String dependencyStatus() {
        return deps.isReady() ? deps.summary() : deps.status();
    }

    @Override
    public PlayerState state() {
        // position first: if the track ends in between, a position of the old track is harmless
        long position = player.positionSec();
        Track current = player.currentTrack();
        return new PlayerState(current == null ? null : info(current), current == null ? 0 : position, player.isPaused(),
                player.getVolume(), player.getRepeat(), player.queueSnapshot().stream().map(MusicBotService::info).toList(),
                config.headBob, config.headBobStrength);
    }

    @Override
    public List<LibraryEntry> library() {
        List<Library.Entry> entries = library.entries();
        List<LibraryEntry> result = new ArrayList<>(entries.size());
        for (int i = 0; i < entries.size(); i++) result.add(entry(i + 1, entries.get(i)));
        return result;
    }

    @Override
    public List<LibraryEntry> searchLibrary(String query) {
        List<Library.Entry> entries = library.entries();
        return library.search(Objects.requireNonNullElse(query, "")).stream()
                .filter(pos -> pos <= entries.size())
                .map(pos -> entry(pos, entries.get(pos - 1))).toList();
    }

    @Override
    public synchronized List<LogEntry> log(long sinceId) {
        return log.stream().filter(e -> e.id() > sinceId).toList();
    }

    /** Adds a line to the log. */
    public void log(String text) {
        LogEntry entry;
        synchronized (this) {
            entry = new LogEntry(++logId, System.currentTimeMillis(), text);
            log.addLast(entry);
            while (log.size() > MAX_LOG) log.removeFirst();
        }
        fire(l -> l.onLog(entry));
    }

    // ---------------------------------------------------------------- playing

    @Override
    public CompletableFuture<PlayResult> play(String query, PlayMode mode, boolean wholePlaylist, String requestedBy) {
        return play(query, mode, wholePlaylist, requestedBy, true);
    }

    /**
     * @param allowLocal whether absolute file paths may be played (owners only)
     */
    public CompletableFuture<PlayResult> play(String query, PlayMode mode, boolean wholePlaylist, String requestedBy, boolean allowLocal) {
        Objects.requireNonNull(mode, "mode");
        if (query == null || query.isBlank()) return CompletableFuture.failedFuture(new MusicBotException(Reason.INVALID, "Empty query"));
        try {
            requireReady();
        } catch (MusicBotException e) {
            return CompletableFuture.failedFuture(e);
        }
        boolean loadPlaylist = wholePlaylist || config.loadFullPlaylists;
        String requester = requester(requestedBy);
        return CompletableFuture.supplyAsync(() -> {
            TrackResolver.Result result = resolve(query, requester, allowLocal, loadPlaylist);
            return enqueue(withLibraryCache(result.tracks()), result.playlistTitle(), mode);
        }, resolveExecutor);
    }

    @Override
    public PlayResult playLibrary(List<Integer> positions, PlayMode mode, String requestedBy) {
        Objects.requireNonNull(mode, "mode");
        requireReady();
        String requester = requester(requestedBy);
        List<Track> tracks = positions.stream().filter(Objects::nonNull).map(library::get).filter(Objects::nonNull)
                .map(e -> library.toTrack(e, requester)).toList();
        if (tracks.isEmpty()) throw new MusicBotException(Reason.NOT_FOUND, "Nothing found in the library.");
        return enqueue(tracks, null, mode);
    }

    private PlayResult enqueue(List<Track> tracks, String playlistTitle, PlayMode mode) {
        boolean wasPlaying = player.currentTrack() != null;
        int added = player.enqueue(tracks, mode != PlayMode.QUEUE, mode == PlayMode.NOW);
        if (added == 0) throw new MusicBotException(Reason.QUEUE_FULL, "The queue is full (" + config.maxQueueSize + ").");
        return new PlayResult(tracks.subList(0, added).stream().map(MusicBotService::info).toList(), tracks.size(), playlistTitle, wasPlaying);
    }

    /** Replaces tracks that are already downloaded with the local library file. */
    private List<Track> withLibraryCache(List<Track> tracks) {
        if (!config.useLibraryCache) return tracks;
        return tracks.stream().map(t -> {
            int pos = t.localFile() ? -1 : library.indexOfSource(t.source());
            Library.Entry entry = pos > 0 ? library.get(pos) : null;
            return entry == null ? t : library.toTrack(entry, t.requestedBy());
        }).toList();
    }

    private TrackResolver.Result resolve(String query, String requestedBy, boolean allowLocal, boolean wholePlaylist) {
        try {
            return resolver.resolve(query, requestedBy, allowLocal, wholePlaylist);
        } catch (TrackResolver.ResolveException e) {
            throw new MusicBotException(Reason.NOT_FOUND, e.getMessage());
        } catch (MusicBotException e) {
            throw e;
        } catch (Exception e) {
            MusicBotClient.LOGGER.error("Failed to resolve {}", query, e);
            throw new MusicBotException(Reason.FAILED, "Error: " + e.getMessage());
        }
    }

    @Override
    public TrackInfo skip(int count) {
        if (count < 1) throw new IllegalArgumentException("count must be at least 1");
        Track skipped = player.skip(count);
        return skipped == null ? null : info(skipped);
    }

    @Override
    public void stop() {
        player.stop();
    }

    @Override
    public boolean pause() {
        return player.setPaused(true);
    }

    @Override
    public boolean resume() {
        return player.setPaused(false);
    }

    @Override
    public boolean seek(long seconds) {
        if (seconds < 0) throw new IllegalArgumentException("seconds must not be negative");
        return player.seek(seconds);
    }

    @Override
    public void setVolume(int volume) {
        if (volume < 0 || volume > 200) throw new IllegalArgumentException("volume must be 0-200");
        player.setVolume(volume);
        config.volume = volume;
        config.save();
    }

    @Override
    public void setRepeat(RepeatMode mode) {
        player.setRepeat(Objects.requireNonNull(mode, "mode"));
    }

    // ---------------------------------------------------------------- queue

    @Override
    public void shuffle() {
        player.shuffle();
    }

    @Override
    public int clearQueue() {
        return player.clearQueue();
    }

    @Override
    public TrackInfo removeFromQueue(int position) {
        Track removed = player.remove(position);
        return removed == null ? null : info(removed);
    }

    @Override
    public TrackInfo moveInQueue(int from, int to) {
        Track moved = player.move(from, to);
        return moved == null ? null : info(moved);
    }

    // ---------------------------------------------------------------- library

    @Override
    public CompletableFuture<DownloadResult> download(String query, String requestedBy) {
        return download(query, requestedBy, msg -> {
        });
    }

    /**
     * @param progress receives a message when the downloads start, e.g. "Downloading 3 tracks..."
     */
    public CompletableFuture<DownloadResult> download(String query, String requestedBy, Consumer<String> progress) {
        try {
            requireReady();
        } catch (MusicBotException e) {
            return CompletableFuture.failedFuture(e);
        }
        String requester = requester(requestedBy);
        if (query == null || query.isBlank()) {
            Track current = player.currentTrack();
            if (current == null || current.localFile()) {
                return CompletableFuture.failedFuture(new MusicBotException(Reason.NOTHING_PLAYING, "No track from the internet is playing."));
            }
            return downloadMissing(List.of(current), requester, progress);
        }
        return CompletableFuture.supplyAsync(() -> resolve(query, requester, false, config.loadFullPlaylists).tracks(), resolveExecutor)
                .thenCompose(tracks -> downloadMissing(tracks, requester, progress));
    }

    private CompletableFuture<DownloadResult> downloadMissing(List<Track> tracks, String requestedBy, Consumer<String> progress) {
        List<LibraryEntry> alreadySaved = new ArrayList<>();
        List<Track> missing = new ArrayList<>();
        for (Track track : tracks) {
            int pos = library.indexOfSource(track.source());
            Library.Entry entry = pos > 0 ? library.get(pos) : null;
            if (entry != null) {
                alreadySaved.add(entry(pos, entry));
            } else {
                missing.add(track);
            }
        }
        if (missing.isEmpty()) return CompletableFuture.completedFuture(new DownloadResult(List.of(), alreadySaved, List.of()));
        progress.accept(missing.size() == 1 ? "Downloading: " + missing.getFirst().title()
                : "Downloading " + missing.size() + " tracks" + (alreadySaved.isEmpty() ? "" : " (" + alreadySaved.size() + " already saved)") + "...");
        return downloader.downloadAll(missing, requestedBy).thenApply(result -> new DownloadResult(
                result.saved().stream().map(e -> {
                    int pos = library.indexOfSource(e.source());
                    return entry(pos, e);
                }).toList(),
                alreadySaved, result.errors()));
    }

    @Override
    public LibraryEntry removeFromLibrary(int position) {
        Library.Entry removed = library.remove(position);
        return removed == null ? null : entry(position, removed);
    }

    // ---------------------------------------------------------------- voice chat and more

    @Override
    public void joinGroup(String name, String password) {
        if (name == null || !isSafeArgument(name) || (password != null && !isSafeArgument(password))) {
            throw new IllegalArgumentException("Group name and password must not be empty, longer than 64 characters or contain quotes or backslashes.");
        }
        // Group name and password are passed as quoted strings: /voicechat join "name" "password"
        String command = "voicechat join \"" + name + "\"" + (password == null ? "" : " \"" + password + "\"");
        clientThread.execute(() -> gameCommands.accept(command));
    }

    @Override
    public void leaveGroup() {
        clientThread.execute(() -> gameCommands.accept("voicechat leave"));
    }

    private static boolean isSafeArgument(String s) {
        return !s.isEmpty() && s.length() <= 64 && s.chars().noneMatch(c -> c == '"' || c == '\\' || c < 32);
    }

    @Override
    public void setHeadBob(boolean enabled) {
        config.headBob = enabled;
        config.save();
        stateChanged();
    }

    @Override
    public void setHeadBobStrength(float degrees) {
        if (!(degrees >= 1 && degrees <= 45)) throw new IllegalArgumentException("strength must be 1-45");
        config.headBobStrength = degrees;
        config.headBob = true;
        config.save();
        stateChanged();
    }

    @Override
    public void runCommand(String command) {
        runCommand(command, "API");
    }

    /**
     * Runs a command with owner rights; the replies go to the log.
     *
     * @param source shown in the log and as requester, e.g. "WebPanel"
     * @throws IllegalArgumentException if the command is empty
     */
    public void runCommand(String command, String source) {
        String line = command == null ? "" : command.trim();
        if (line.startsWith(config.commandPrefix)) line = line.substring(config.commandPrefix.length()).trim();
        if (line.isEmpty()) throw new IllegalArgumentException("Empty command");
        CommandHandler handler = commands;
        if (handler == null) throw new IllegalStateException("Commands are not available yet");
        String finalLine = line;
        log("> " + finalLine);
        CommandSender sender = new CommandSender(source, null, CommandSender.Role.WEB);
        clientThread.execute(() -> handler.handle(sender, finalLine));
    }

    // ---------------------------------------------------------------- events

    @Override
    public void addListener(MusicBotListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    @Override
    public void removeListener(MusicBotListener listener) {
        listeners.remove(listener);
    }

    /** Sends the new state to the listeners; changes in quick succession are combined. */
    private void stateChanged() {
        if (!statePending.compareAndSet(false, true)) return;
        submit(() -> {
            statePending.set(false);
            PlayerState state = state();
            listeners.forEach(l -> safely(() -> l.onStateChange(state)));
        });
    }

    private void fire(Consumer<MusicBotListener> event) {
        if (listeners.isEmpty()) return;
        submit(() -> listeners.forEach(l -> safely(() -> event.accept(l))));
    }

    private void submit(Runnable task) {
        try {
            events.execute(task);
        } catch (RejectedExecutionException ignored) {
            // shutting down
        }
    }

    private static void safely(Runnable call) {
        try {
            call.run();
        } catch (Throwable t) {
            MusicBotClient.LOGGER.error("A music bot listener failed", t);
        }
    }

    // ---------------------------------------------------------------- helpers

    private void requireReady() {
        if (deps.isReady()) return;
        throw new MusicBotException(Reason.NOT_READY, deps.state() == DependencyManager.State.FAILED
                ? "Not ready: " + deps.status()
                : "Not ready yet - " + deps.status());
    }

    private static String requester(String requestedBy) {
        return requestedBy == null || requestedBy.isBlank() ? "API" : requestedBy.trim();
    }

    public static TrackInfo info(Track track) {
        return new TrackInfo(track.title(), track.localFile() ? null : track.source(), track.durationSec(),
                track.localFile(), track.requestedBy());
    }

    private static LibraryEntry entry(int position, Library.Entry e) {
        return new LibraryEntry(position, e.title(), e.source(), e.durationSec(), e.addedBy(), e.addedAt());
    }

    /** Unwraps the {@link CompletionException} of a failed future. */
    public static Throwable cause(Throwable t) {
        while (t instanceof CompletionException && t.getCause() != null) t = t.getCause();
        return t;
    }

    public void shutdown() {
        resolveExecutor.shutdownNow();
        downloader.shutdown();
        events.shutdownNow();
    }
}
