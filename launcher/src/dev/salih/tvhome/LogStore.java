package dev.salih.tvhome;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Comparator;

/**
 * The last day of the system's log in files of up to half an hour. A file goes once its last line is a day old, or
 * earlier, oldest first, when all of them together pass the size limit. Files are looked at only when a new one starts,
 * so nothing runs while no line comes. No Android in here: launcher/test.sh runs it.
 */
final class LogStore {
    static final long KEEP_MS = 24 * 3600_000L, FILE_MS = 30 * 60_000L;
    private static final String END = ".log";

    interface Clock { long now(); }

    private final File dir;
    private final long maxTotal, maxFile, minFree;
    private final Clock clock;

    /** minFree: with less free storage than this, append() fails rather than fill the TV. */
    LogStore(File dir, long maxTotal, long minFree, Clock clock) {
        this.dir = dir;
        this.maxTotal = maxTotal;
        this.maxFile = maxTotal / 16;
        this.minFree = minFree;
        this.clock = clock;
    }

    /** Ours, oldest first. */
    File[] files() {
        File[] found = dir.listFiles((d, name) -> name.endsWith(END));
        if (found == null) return new File[0];
        Arrays.sort(found, Comparator.comparingLong(File::lastModified).thenComparing(File::getName));
        return found;
    }

    /** When the last line was written, or 0 with none, or when the clock is behind it (not set yet after a start). */
    long lastWrite() {
        File[] all = files();
        long at = all.length == 0 ? 0 : all[all.length - 1].lastModified();
        return at > clock.now() ? 0 : at;
    }

    /** Writes everything from in until it ends. Unbuffered, so what was read survives this process. */
    void append(InputStream in) throws IOException {
        byte[] buf = new byte[16 * 1024];
        FileOutputStream out = null;
        try {
            long started = 0, size = 0;
            for (int n; (n = in.read(buf)) > 0; ) {
                long now = clock.now();
                if (out == null || size >= maxFile || now - started >= FILE_MS || now < started) {
                    if (out != null) out.close();
                    out = null;
                    out = open(now);
                    started = now;
                    size = 0;
                }
                out.write(buf, 0, n);
                size += n;
            }
        } finally {
            if (out != null) out.close();
        }
    }

    private FileOutputStream open(long now) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("can't create " + dir);
        prune(now);
        if (dir.getUsableSpace() < minFree) throw new IOException("storage is nearly full");
        long name = now;
        while (new File(dir, name + END).exists()) name++;
        return new FileOutputStream(new File(dir, name + END));
    }

    /** Leaves room for one more full file under the limit. */
    void prune(long now) {
        File[] all = files();
        long total = maxFile;
        for (File f : all) total += f.length();
        for (File f : all) {
            if (now - f.lastModified() < KEEP_MS && total <= maxTotal) continue;
            long size = f.length();
            if (f.delete()) total -= size;
        }
    }

    /** Everything kept, oldest first. */
    void copyTo(OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        for (File f : files()) {
            try (FileInputStream in = new FileInputStream(f)) {
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            }
        }
    }
}
