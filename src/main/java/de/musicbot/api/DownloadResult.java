package de.musicbot.api;

import java.util.List;

/**
 * Result of {@link MusicBotApi#download}.
 *
 * @param saved        the newly saved library entries
 * @param alreadySaved entries that were already in the library before
 * @param errors       one message per track that could not be saved
 */
public record DownloadResult(List<LibraryEntry> saved, List<LibraryEntry> alreadySaved, List<String> errors) {

    public DownloadResult {
        saved = List.copyOf(saved);
        alreadySaved = List.copyOf(alreadySaved);
        errors = List.copyOf(errors);
    }
}
