package dev.salih.tvhome;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Something half-watched: a row an app published to the TV's Watch Next table, or a YouTube video the history saw.
 * Holds the list rules too, free of Android so launcher/test.sh runs them on the computer. The rules are adapted from
 * cleanyourtv's Continue Watching app (MIT).
 */
final class Entry {
    // TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_*
    static final int CONTINUE = 0, NEXT = 1, NEW = 2, WATCHLIST = 3;

    static final long MAX_AGE_MS = 90L * 24 * 60 * 60_000;
    static final float FINISHED = 0.95f;
    static final int MAX = 8;

    final String pkg, title;
    final String episodeTitle, season, episode;   // each may be null
    final String poster, intentUri;               // each may be null
    final int type;
    final long watchedMs, positionMs, durationMs;   // when it was last watched; 0 = the app didn't say

    Entry(String pkg, String title, String episodeTitle, String season, String episode, String poster, String intentUri,
          int type, long watchedMs, long positionMs, long durationMs) {
        this.pkg = pkg; this.title = title; this.episodeTitle = episodeTitle; this.season = season; this.episode = episode;
        this.poster = poster; this.intentUri = intentUri; this.type = type;
        this.watchedMs = watchedMs; this.positionMs = positionMs; this.durationMs = durationMs;
    }

    /** App plus title: a series is one entry, whichever episode it is at. */
    String key() { return pkg + "|" + fold(title); }

    /** Short and shell-safe, for the command that opens an entry over ADB. Stays the same between episodes. */
    String id() { return idOf(key()); }

    /** The id of the entry with this key(), e.g. a hidden one, which the list no longer holds. */
    static String idOf(String key) {
        long h = 0xcbf29ce484222325L;   // FNV-1a
        for (char c : key.toCharArray()) { h ^= c; h *= 0x100000001b3L; }
        return String.format(Locale.ROOT, "%016x", h);
    }

    /** 0..1, or -1 when the app didn't say. */
    float progress() { return durationMs <= 0 || positionMs <= 0 ? -1f : Math.min(1f, (float) positionMs / durationMs); }

    /** Rounded up, or -1 when unknown. */
    int minutesLeft() {
        if (progress() < 0 || positionMs >= durationMs) return -1;
        return (int) ((durationMs - positionMs + 59_999) / 60_000);
    }

    /** "S5 E15 · The Feud", "E12", the episode's title alone, or null. */
    String episodeLine() {
        StringBuilder b = new StringBuilder();
        if (episode != null && !episode.isEmpty()) {
            if (season != null && !season.isEmpty()) b.append('S').append(season).append(' ');
            b.append('E').append(episode);
        }
        if (episodeTitle != null && !episodeTitle.isEmpty() && !fold(episodeTitle).equals(fold(title)))
            b.append(b.length() > 0 ? " · " : "").append(episodeTitle);
        return b.length() == 0 ? null : b.toString();
    }

    /** Lower case, letters and digits only: "The Office (US)" and "the office us" match. */
    static String fold(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toLowerCase(Locale.ROOT).toCharArray()) if (Character.isLetterOrDigit(c)) b.append(c);
        return b.toString();
    }

    /**
     * What to show, newest first, at most MAX: one entry per app and title, from an app that can be opened, watched in
     * the last 90 days, not finished, not hidden since it was last watched, and no promotions (types "new" and
     * "watchlist"). The newest row speaks for its title, so finishing something also retires the app's older row.
     */
    static List<Entry> pick(Collection<Entry> all, long nowMs, Map<String, Long> hidden, Predicate<String> openable) {
        Map<String, Entry> newest = new HashMap<>();
        for (Entry e : all) {
            if (fold(e.title).isEmpty() || e.type == NEW || e.type == WATCHLIST) continue;
            newest.merge(e.key(), e, (a, b) -> b.watchedMs > a.watchedMs ? b : a);
        }
        List<Entry> out = new ArrayList<>();
        for (Entry e : newest.values()) {
            if (e.progress() >= FINISHED || nowMs - e.watchedMs > MAX_AGE_MS) continue;
            Long hiddenAt = hidden.get(e.key());
            if (hiddenAt != null && e.watchedMs <= hiddenAt) continue;
            if (openable.test(e.pkg)) out.add(e);
        }
        out.sort(Comparator.comparingLong((Entry e) -> e.watchedMs).reversed());
        return out.size() > MAX ? new ArrayList<>(out.subList(0, MAX)) : out;
    }

    /** "1:27:46" in seconds, -1 if it isn't a length. */
    static long seconds(String length) {
        if (length == null || !length.matches("\\d+(:\\d{2}){1,2}")) return -1;
        long s = 0;
        for (String part : length.split(":")) s = s * 60 + Long.parseLong(part);
        return s;
    }

    /**
     * Whether a YouTube search result is the video that was playing. The length must agree (uploads of the same episode
     * differ in it), plus the title or the channel: YouTube translates titles, and joint videos name several channels.
     */
    static boolean sameVideo(String title, String channel, long durationMs, String foundTitle, String foundChannel, String foundLength) {
        long s = seconds(foundLength);
        if (s < 0 || Math.abs(s * 1000 - durationMs) > 2000) return false;
        String ch = fold(channel);
        return fold(title).equals(fold(foundTitle)) || (!ch.isEmpty() && fold(foundChannel).contains(ch));
    }
}
