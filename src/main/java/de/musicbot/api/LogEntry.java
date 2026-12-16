package de.musicbot.api;

/**
 * A line of the bot log: every reply of the bot and every command from the web panel or the API.
 *
 * @param id   increasing number, see {@link MusicBotApi#log(long)}
 * @param time time in milliseconds since the epoch
 * @param text the line
 */
public record LogEntry(long id, long time, String text) {
}
