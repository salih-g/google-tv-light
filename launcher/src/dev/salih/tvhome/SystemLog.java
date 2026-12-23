package dev.salih.tvhome;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/**
 * Keeps the last day of Android's own log (docs/system-log.md). Android holds only the last minutes in memory, and
 * those are gone when its system process crashes, so what led to a crash couldn't be read afterwards. A logcat process
 * writes into a pipe and a thread copies it to files; when Home's process ends, the pipe breaks and logcat ends too.
 * Needs READ_LOGS, granted over ADB; without it nothing starts.
 */
final class SystemLog {
    private static final String TAG = "SystemLog";
    private static final long MAX_TOTAL = 64L << 20, MIN_FREE = 300L << 20;
    private static final long SHORT_MS = 10_000;
    private static final int MAX_SHORT = 3;
    private static boolean started;

    private SystemLog() { }

    static LogStore store(Context c) {
        return new LogStore(new File(c.getFilesDir(), "log"), MAX_TOTAL, MIN_FREE, System::currentTimeMillis);
    }

    static synchronized void start(Context c) {
        if (started || c.checkSelfPermission(android.Manifest.permission.READ_LOGS) != PackageManager.PERMISSION_GRANTED) return;
        started = true;
        LogStore store = store(c);
        new Thread(() -> run(store), "system-log").start();
    }

    /** logd ends a logcat that falls behind; go on from the last line then. Ending at once again and again: give up. */
    private static void run(LogStore store) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        try {
            for (int quick = 0; quick < MAX_SHORT; ) {
                long at = SystemClock.elapsedRealtime();
                follow(store);
                quick = SystemClock.elapsedRealtime() - at < SHORT_MS ? quick + 1 : 0;
                SystemClock.sleep(1000);
            }
            Log.w(TAG, "logcat keeps ending; no log until Home starts again");
        } catch (IOException e) {
            Log.w(TAG, "no log until Home starts again", e);
        }
    }

    private static void follow(LogStore store) throws IOException {
        long last = store.lastWrite();
        String since = last == 0 ? "" : String.format(Locale.ROOT, " -T %d.%03d", last / 1000, last % 1000);
        java.lang.Process logcat = new ProcessBuilder(("logcat -v threadtime -b system,events,crash" + since).split(" "))
                .redirectErrorStream(true).start();
        try {
            logcat.getOutputStream().close();
            store.append(logcat.getInputStream());
        } finally {
            logcat.destroy();
        }
    }
}
