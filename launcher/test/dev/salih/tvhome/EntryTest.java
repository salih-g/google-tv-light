package dev.salih.tvhome;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** The continue-watching list rules, run on the computer by launcher/test.sh. */
public final class EntryTest {
    private static final long NOW = 1_800_000_000_000L, DAY = 24L * 60 * 60_000, MIN = 60_000;
    private static int failed;

    private static Entry e(String pkg, String title, int type, long ago, long pos, long dur) {
        return new Entry(pkg, title, null, null, null, null, null, type, NOW - ago, pos, dur);
    }

    private static Entry episode(String title, String episodeTitle, String season, String episode) {
        return new Entry("p", title, episodeTitle, season, episode, null, null, 0, NOW, 0, 0);
    }

    private static List<String> titles(Map<String, Long> hidden, Entry... all) {
        List<String> out = new ArrayList<>();
        for (Entry x : Entry.pick(Arrays.asList(all), NOW, hidden, pkg -> !pkg.equals("gone"))) out.add(x.title);
        return out;
    }

    private static void check(String what, Object want, Object got) {
        if (Objects.equals(want, got)) return;
        failed++;
        System.out.println("FAIL " + what + ": want " + want + ", got " + got);
    }

    public static void main(String[] args) {
        Map<String, Long> none = Collections.emptyMap();

        check("newest first, one per app and title", Arrays.asList("Prime", "DARK!", "Dark"), titles(none,
                e("netflix", "Dark", 0, 3 * DAY, 10, 100), e("prime", "Prime", 0, DAY, 10, 100),
                e("netflix", "DARK!", Entry.NEXT, 2 * DAY, 0, 0), e("prime", "Dark", 0, 4 * DAY, 10, 100)));
        check("drops old, finished, promoted, unopenable and untitled", Collections.singletonList("Keep"), titles(none,
                e("a", "Keep", 0, 90 * DAY - 1, 10, 100), e("a", "Old", 0, 91 * DAY, 10, 100), e("a", "Done", 0, DAY, 96, 100),
                e("a", "Promo", Entry.NEW, DAY, 0, 0), e("a", "Later", Entry.WATCHLIST, DAY, 0, 0),
                e("gone", "Gone", 0, DAY, 10, 100), e("a", "  ", 0, DAY, 10, 100), e("a", null, 0, DAY, 10, 100)));
        check("finishing retires the app's older row", Collections.emptyList(), titles(none,
                e("yt", "Video", 0, 30 * DAY, 10, 100), e("yt", "Video", 0, DAY, 100, 100)));
        check("a promotion doesn't replace what was watched", Collections.singletonList("Show"), titles(none,
                e("a", "Show", 0, 2 * DAY, 10, 100), e("a", "Show", Entry.NEW, DAY, 0, 0)));
        Map<String, Long> hidden = Collections.singletonMap("a|show", NOW - 2 * DAY);
        check("hidden stays away", Collections.emptyList(), titles(hidden, e("a", "Show", 0, 3 * DAY, 10, 100)));
        check("hidden comes back when watched again", Collections.singletonList("Show"), titles(hidden, e("a", "Show", 0, DAY, 10, 100)));
        Entry[] many = new Entry[30];
        for (int i = 0; i < many.length; i++) many[i] = e("a", "Show " + i, 0, i, 1, 10);
        check("at most MAX", Entry.MAX, titles(none, many).size());

        check("id ignores the episode", episode("Dark", "One", "1", "1").id(), episode("Dark", "Two", "1", "2").id());
        check("id is shell-safe", true, episode("Yaprak Dökümü; $(x)", null, null, null).id().matches("[0-9a-f]{16}"));
        check("episode, full", "S5 E15 · The Feud", episode("Modern Family", "The Feud", "5", "15").episodeLine());
        check("episode, number only", "E7", episode("News", null, null, "7").episodeLine());
        check("episode, title only", "TRT Nostalji", episode("Video", "TRT Nostalji", null, null).episodeLine());
        check("episode, same as title", null, episode("Dark", "dark", null, null).episodeLine());
        check("minutes round up", 23, e("p", "t", 0, 0, 37 * MIN, 60 * MIN - 30_000).minutesLeft());
        check("minutes unknown", -1, e("p", "t", 0, 0, 0, 100).minutesLeft());
        check("no length, no progress", -1f, e("p", "t", 0, 0, 5000, 0).progress());

        check("length h:mm:ss", 5266L, Entry.seconds("1:27:46"));
        check("length m:ss", 609L, Entry.seconds("10:09"));
        check("length of a live stream", -1L, Entry.seconds("CANLI"));
        // real answers: other uploads of an episode, a joint video, a translated title
        String t = "Yaprak Dökümü 2. Bölüm - Full Bölüm", ch = "Yaprak Dökümü";
        check("same video", true, Entry.sameVideo(t, ch, 5_266_400, t, ch, "1:27:46"));
        check("another upload", false, Entry.sameVideo(t, ch, 5_266_400, t, ch, "1:13:26"));
        check("joint video", true, Entry.sameVideo("playing house music", "Chris Luno", 6_699_541, "playing house music", "Chris Luno ve KAYO", "1:51:40"));
        check("translated title", true, Entry.sameVideo("Shanty Home", "Senin Devrin", 609_000, "Gecekondu", "Senin Devrin", "10:09"));
        check("same length only", false, Entry.sameVideo("A", "B", 609_000, "C", "D", "10:09"));
        check("no channel isn't a match", false, Entry.sameVideo("A", "", 609_000, "C", "D", "10:09"));

        if (failed > 0) System.exit(1);
        System.out.println("EntryTest: all passed");
    }
}
