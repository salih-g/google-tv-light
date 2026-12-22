package dev.salih.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.tv.TvContract;
import android.media.tv.TvInputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The change stream for the wall panel (docs/panel.md): one JSON line per change, sent to the clients of PanelSocket,
 * never to the system log (titles stay off it). Lines come from Android's own change notices (broadcasts, observers,
 * session callbacks), never from a timer. SessionListener starts it, since that service lives as long as Home may
 * follow media sessions.
 *
 * Kept light for the TV: with no client connected a notice is dropped where it arrives, and nothing is read or built.
 * With one, the thread that got the notice (often Home's main thread) only hands it to OUT, a single thread that reads
 * the state, builds the line and queues it; that thread ends after 30 s with nothing to do. State is read and lines
 * are queued with Panel.class held (never taken on the main thread), the lock PanelSocket takes to give a new client the current state, so none comes before or in
 * between.
 */
final class Panel {
    static final String TAG = "TvHomePanel";
    private static final String VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION",
            MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION", STREAM = "android.media.EXTRA_VOLUME_STREAM_TYPE";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // No thread until there is work; one at most; it ends when idle. Its single thread keeps the notices in order.
    private static final ThreadPoolExecutor OUT = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    private static volatile Watch watch;
    private static String lastNow, lastVolume;   // guarded by Panel.class

    private Panel() { }

    /** True while a client is connected; checked first, so a notice with nobody listening costs nothing more. */
    private static boolean live() {
        Watch w = watch;
        return w != null && w.socket.connected();
    }

    // ---------- notices: called on any thread, cheap ----------

    /** A list the panel should read again: "apps", "continue" or "input". */
    static void changed(String kind) {
        if (live()) OUT.execute(() -> send(kind, fields("changed", true)));
    }

    /** Home or the panel switched to an input: the panel knows which one without reading /inputs. */
    static void inputSwitched(Context c, String id) {
        if (live()) OUT.execute(() -> send("input", fields("current", id)));
    }

    /** A media session changed; the snapshot is read and compared on OUT. */
    static void sessions(Context c, List<MediaController> controllers) {
        if (!live()) return;
        Context app = c.getApplicationContext();
        List<MediaController> list = new ArrayList<>(controllers);
        OUT.execute(() -> now(app, list));
    }

    private static void volume(Context c) {
        if (live()) OUT.execute(() -> {
            synchronized (Panel.class) {   // read with the lock held: not older than a new client's first lines
                JSONObject v = volumeFields(c);
                if (v.toString().equals(lastVolume)) return;   // Android sends one notice per stream that follows music
                lastVolume = v.toString();
                send("volume", v);
            }
        });
    }

    private static void screen(boolean on) {
        if (live()) OUT.execute(() -> send("screen", fields("on", on)));
    }

    // ---------- lines: on OUT or on the socket's accept thread ----------

    private static synchronized void send(String kind, JSONObject fields) {
        Watch w = watch;
        if (w == null) return;
        String line = line(kind, fields);
        if (line != null) w.socket.send(line);
    }

    private static String line(String kind, JSONObject fields) {
        try {
            JSONObject line = new JSONObject().put("kind", kind).put("at", System.currentTimeMillis());
            for (java.util.Iterator<String> k = fields.keys(); k.hasNext(); ) { String key = k.next(); line.put(key, fields.get(key)); }
            return line.toString();
        } catch (JSONException e) {
            Log.w(TAG, "line not written", e);
            return null;
        }
    }

    private static JSONObject fields(Object... kv) {
        JSONObject o = new JSONObject();
        try { for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1] == null ? JSONObject.NULL : kv[i + 1]); }
        catch (JSONException e) { throw new IllegalStateException(e); }
        return o;
    }

    /**
     * Sends the snapshot when it differs from the last one sent. position_at_ms is left out of the comparison: it is
     * worked out from two clocks on every snapshot. A seek still goes out, as position_ms changes.
     */
    private static void now(Context c, List<MediaController> controllers) {
        synchronized (Panel.class) {   // read with the lock held: not older than a new client's first lines
            JSONObject now = Now.json(Now.snapshot(c, controllers));
            String key = nowKey(now);
            if (key.equals(lastNow)) return;
            lastNow = key;
            send("now", now);
        }
    }

    private static String nowKey(JSONObject now) {
        try { JSONObject o = new JSONObject(now.toString()); o.remove("position_at_ms"); return o.toString(); }
        catch (JSONException e) { throw new IllegalStateException(e); }
    }

    private static JSONObject volumeFields(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        return fields("level", am.getStreamVolume(AudioManager.STREAM_MUSIC), "max", am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                "muted", am.isStreamMute(AudioManager.STREAM_MUSIC));
    }

    /**
     * What a new client gets first: now, volume, screen, then a "changed" line for each list. Runs on the accept thread
     * with the lock held, after the client counts as connected, so a change from then on is queued behind these lines.
     */
    private static List<String> hello(Context c) {
        List<String> out = new ArrayList<>();
        JSONObject now = Now.json(Now.snapshot(c, Now.sessions(c))), volume = volumeFields(c);
        lastNow = nowKey(now);
        lastVolume = volume.toString();
        out.add(line("now", now));
        out.add(line("volume", volume));
        out.add(line("screen", fields("on", c.getSystemService(PowerManager.class).isInteractive())));
        for (String list : new String[]{"input", "apps", "continue"}) out.add(line(list, fields("changed", true)));
        out.removeIf(java.util.Objects::isNull);
        return out;
    }

    // ---------- watching ----------

    static synchronized void start(Context context) {
        if (watch != null) return;
        try {
            watch = new Watch(context.getApplicationContext());
        } catch (IOException e) {   // the socket's name is taken: another copy of Home still holds it
            Log.w(TAG, "panel socket not opened", e);
        }
    }

    static synchronized void stop() {
        if (watch == null) return;
        watch.close();
        watch = null;
    }

    private static final class Watch {
        private final Context c;
        final PanelSocket socket;
        private final Runnable continueChanged = () -> changed("continue");

        private final BroadcastReceiver volume = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent i) {
                if (i.getIntExtra(STREAM, -1) == AudioManager.STREAM_MUSIC) volume(c);
            }
        };
        private final BroadcastReceiver screen = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent i) { screen(Intent.ACTION_SCREEN_ON.equals(i.getAction())); }
        };
        private final BroadcastReceiver apps = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent i) {
                if (Intent.ACTION_PACKAGE_REMOVED.equals(i.getAction()) && i.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
                changed("apps");
            }
        };
        // Watch Next rows come in bursts (an app rewrites several at once): one line when they settle.
        private final ContentObserver items = new ContentObserver(MAIN) {
            @Override public void onChange(boolean self) {
                if (!live()) return;
                MAIN.removeCallbacks(continueChanged);
                MAIN.postDelayed(continueChanged, 300);
            }
        };
        private final TvInputManager.TvInputCallback inputs = new TvInputManager.TvInputCallback() {
            @Override public void onInputStateChanged(String id, int state) { changed("input"); }
            @Override public void onInputAdded(String id) { changed("input"); }
            @Override public void onInputRemoved(String id) { changed("input"); }
            @Override public void onInputUpdated(String id) { changed("input"); }
        };

        Watch(Context c) throws IOException {
            this.c = c;
            socket = new PanelSocket(Panel.class, () -> hello(c));
            IntentFilter v = new IntentFilter(VOLUME_CHANGED); v.addAction(MUTE_CHANGED);
            c.registerReceiver(volume, v);
            IntentFilter s = new IntentFilter(Intent.ACTION_SCREEN_ON); s.addAction(Intent.ACTION_SCREEN_OFF);
            c.registerReceiver(screen, s);
            IntentFilter p = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
            p.addAction(Intent.ACTION_PACKAGE_REMOVED); p.addAction(Intent.ACTION_PACKAGE_CHANGED); p.addDataScheme("package");
            c.registerReceiver(apps, p);
            c.getContentResolver().registerContentObserver(ContinueProvider.ITEMS, false, items);
            if (Continue.allowed(c)) c.getContentResolver().registerContentObserver(TvContract.WatchNextPrograms.CONTENT_URI, true, items);
            TvInputManager tim = c.getSystemService(TvInputManager.class);
            if (tim != null) tim.registerCallback(inputs, MAIN);
        }

        void close() {
            socket.close();
            c.unregisterReceiver(volume);
            c.unregisterReceiver(screen);
            c.unregisterReceiver(apps);
            c.getContentResolver().unregisterContentObserver(items);
            MAIN.removeCallbacks(continueChanged);
            TvInputManager tim = c.getSystemService(TvInputManager.class);
            if (tim != null) tim.unregisterCallback(inputs);
        }
    }
}
