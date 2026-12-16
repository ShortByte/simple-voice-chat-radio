package de.musicbot.api;

/**
 * A song saved in the library.
 *
 * @param position    1-based position, used by {@link MusicBotApi#playLibrary} and {@link MusicBotApi#removeFromLibrary}.
 *                    Positions of later entries move up when an entry is removed.
 * @param title       display title
 * @param url         page URL it was downloaded from
 * @param durationSec duration in seconds, -1 if unknown
 * @param addedBy     name of whoever saved it
 * @param addedAt     time it was saved, in milliseconds since the epoch
 */
public record LibraryEntry(int position, String title, String url, long durationSec, String addedBy, long addedAt) {
}
