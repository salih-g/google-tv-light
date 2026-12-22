package dev.salih.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.media.AudioManager;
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
import java.util.Map;

/**
 * The change stream for the wall panel (docs/panel.md): one JSON line per change, sent to the clients of PanelSocket,
 * never to the system log (titles stay off it). Lines come from Android's own change notices (broadcasts, observers,
 * session callbacks), never from a timer. SessionListener starts it, since that service lives as long as Home may
 * follow media sessions; while it runs, "now" lines come from there too. Every line goes out with Panel.class held,
 * the lock PanelSocket takes to give a new client the current state, so none comes before or in between.
 */
final class Panel {
    static final String TAG = "TvHomePanel";
    private static final String VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION",
            MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION", STREAM = "android.media.EXTRA_VOLUME_STREAM_TYPE";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static String lastNow, lastVolume;

    private Panel() { }

    // ---------- lines ----------

    static synchronized void emit(String kind, JSONObject fields) {
        if (watch == null) return;   // nobody can be connected
        String line = line(kind, fields);
        if (line != null) watch.socket.send(line);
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

    /** A list the panel should read again: "apps", "continue" or "input". */
    static void changed(String kind) { emit(kind, fields("changed", true)); }

    /**
     * The whole now-playing snapshot, when it differs from the last one written. position_at_ms is left out of the
     * comparison: it is worked out from two clocks on every snapshot. A seek still goes out, as position_ms changes.
     */
    static synchronized void now(Map<String, Object> row) {
        JSONObject o = Now.json(row);
        o.remove("position_at_ms");
        String s = o.toString();
        if (s.equals(lastNow)) return;
        lastNow = s;
        emit("now", Now.json(row));
    }

    /** Home or the panel switched to an input: the panel knows which one without reading /inputs. */
    static void inputSwitched(Context c, String id) { emit("input", fields("current", id)); }

    static synchronized void volume(Context c) {
        JSONObject v = volumeFields(c);
        String key = v.toString();
        if (key.equals(lastVolume)) return;   // Android sends one notice per stream that follows music
        lastVolume = key;
        emit("volume", v);
    }

    private static JSONObject volumeFields(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        return fields("level", am.getStreamVolume(AudioManager.STREAM_MUSIC), "max", am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                "muted", am.isStreamMute(AudioManager.STREAM_MUSIC));
    }

    /** What a new client gets first: now, volume, screen, then a "changed" line for each list. Runs with the lock held. */
    private static List<String> hello(Context c) {
        List<String> out = new ArrayList<>();
        out.add(line("now", Now.json(Now.snapshot(c, Now.sessions(c)))));
        out.add(line("volume", volumeFields(c)));
        out.add(line("screen", fields("on", c.getSystemService(PowerManager.class).isInteractive())));
        for (String list : new String[]{"input", "apps", "continue"}) out.add(line(list, fields("changed", true)));
        out.removeIf(java.util.Objects::isNull);
        return out;
    }

    // ---------- watching ----------

    private static Watch watch;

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
            @Override public void onReceive(Context ctx, Intent i) {
                emit("screen", fields("on", Intent.ACTION_SCREEN_ON.equals(i.getAction())));
            }
        };
        private final BroadcastReceiver apps = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent i) {
                if (Intent.ACTION_PACKAGE_REMOVED.equals(i.getAction()) && i.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
                changed("apps");
            }
        };
        // Watch Next rows come in bursts (an app rewrites several at once): one line when they settle.
        private final ContentObserver items = new ContentObserver(MAIN) {
            @Override public void onChange(boolean self) { MAIN.removeCallbacks(continueChanged); MAIN.postDelayed(continueChanged, 300); }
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
