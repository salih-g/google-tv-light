package dev.salih.tvhome;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Run by launcher/test.sh. */
public final class LogStoreTest {
    private static final long HOUR = 3600_000L, T0 = System.currentTimeMillis() / 1000 * 1000;
    private static long now = T0;
    private static int checks;

    public static void main(String[] args) throws IOException {
        File dir = new File(Files.createTempDirectory("logstore").toFile(), "log");
        LogStore s = new LogStore(dir, 1600, 0, () -> now);
        check("nothing yet", s.lastWrite() == 0 && s.files().length == 0);

        append(s, text("first\n"));
        check("last write", s.lastWrite() == T0);
        now = T0 - HOUR;
        check("clock not set: no resume time in the future", s.lastWrite() == 0);

        now = T0 + 2 * HOUR;
        append(s, text("second\n"));
        check("both, oldest first", all(s).equals("first\nsecond\n"));

        // One long stream: a new file every half hour of lines, not one per read.
        now = T0 + 3 * HOUR;
        int before = s.files().length;
        append(s, steps(10, 10 * 60_000L));
        check("a file per half hour", s.files().length - before == 4);

        // A day after its last line a file goes, when the next one starts.
        now = T0 + LogStore.KEEP_MS;
        append(s, text("next day\n"));
        check("a day old is gone", !all(s).contains("first"));
        check("younger stays", all(s).contains("second"));

        // The size limit wins over the day; other files in the folder aren't ours.
        File other = new File(dir, "other.txt");
        Files.write(other.toPath(), new byte[5000]);
        for (int i = 0; i < 60; i++) { now += 1000; append(s, text("x".repeat(99) + "\n")); }
        long total = 0;
        for (File f : s.files()) total += f.length();
        check("limit held: " + total, total <= 1600 && total >= 1300);
        check("not ours is left alone", other.length() == 5000);

        try {
            new LogStore(dir, 1600, Long.MAX_VALUE, () -> now).append(text("y"));
            check("nearly full storage refuses", false);
        } catch (IOException e) { check("nearly full storage refuses", true); }
        System.out.println("LogStoreTest: " + checks + " checks passed");
    }

    private static InputStream text(String s) { return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)); }

    /** n reads of one line each, the clock moving on by step before every one. */
    private static InputStream steps(int n, long step) {
        return new InputStream() {
            private int left = n;
            @Override public int read() { throw new UnsupportedOperationException(); }
            @Override public int read(byte[] b) {
                if (left-- == 0) return -1;
                now += step;
                b[0] = '\n';
                return 1;
            }
        };
    }

    /** The new files get the test's time: the store reads a file's age from the disk. */
    private static void append(LogStore s, InputStream in) throws IOException {
        Set<File> before = new HashSet<>(Arrays.asList(s.files()));
        s.append(in);
        for (File f : s.files()) if (!before.contains(f)) f.setLastModified(now);
    }

    private static String all(LogStore s) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        s.copyTo(out);
        return out.toString("UTF-8");
    }

    private static void check(String what, boolean ok) {
        if (!ok) throw new AssertionError(what);
        checks++;
    }
}
