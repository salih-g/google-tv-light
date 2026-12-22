package dev.salih.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What is playing now, across every app's media session (NowPick chooses one). Read from Android each time, so it is
 * right even before SessionListener has connected; needs that listener allowed, else it says nothing is playing.
 */
final class Now {
    static final String[] COLUMNS = {"state", "package", "app", "title", "subtitle", "position_ms", "position_at_ms",
            "speed", "duration_ms", "actions"};

    private static final long[] ACTIONS = {PlaybackState.ACTION_PLAY, PlaybackState.ACTION_PAUSE, PlaybackState.ACTION_PLAY_PAUSE,
            PlaybackState.ACTION_STOP, PlaybackState.ACTION_SEEK_TO, PlaybackState.ACTION_FAST_FORWARD, PlaybackState.ACTION_REWIND,
            PlaybackState.ACTION_SKIP_TO_NEXT, PlaybackState.ACTION_SKIP_TO_PREVIOUS};
    private static final String[] ACTION_NAMES = {"play", "pause", "play_pause", "stop", "seek_to", "fast_forward", "rewind",
            "next", "previous"};

    private Now() { }

    static List<MediaController> sessions(Context c) {
        try {
            MediaSessionManager m = c.getSystemService(MediaSessionManager.class);
            return m.getActiveSessions(new ComponentName(c, SessionListener.class));
        } catch (SecurityException notAllowed) {   // the listener isn't allowed: no app's session is visible
            return new ArrayList<>();
        }
    }

    /** The snapshot as a row; "state" is "none" and the rest null or 0 when nothing plays. */
    static Map<String, Object> snapshot(Context c, List<MediaController> controllers) {
        int at = pick(controllers);
        Map<String, Object> row = new LinkedHashMap<>();
        for (String col : COLUMNS) row.put(col, null);
        row.put("state", "none");
        row.put("position_ms", -1L); row.put("position_at_ms", 0L); row.put("speed", 0.0); row.put("duration_ms", 0L);
        row.put("actions", new JSONArray());
        if (at < 0) return row;

        MediaController mc = controllers.get(at);
        PlaybackState s = mc.getPlaybackState();
        MediaMetadata m = mc.getMetadata();
        long duration = m == null ? 0 : Math.max(0, m.getLong(MediaMetadata.METADATA_KEY_DURATION));
        // The session's clock is elapsedRealtime; the panel gets wall-clock time so it can run the position on itself.
        long updated = s.getLastPositionUpdateTime();
        long wallAt = updated > 0 ? System.currentTimeMillis() - (SystemClock.elapsedRealtime() - updated) : System.currentTimeMillis();
        JSONArray actions = new JSONArray();
        for (int i = 0; i < ACTIONS.length; i++) if ((s.getActions() & ACTIONS[i]) != 0) actions.put(ACTION_NAMES[i]);
        row.put("state", NowPick.stateName(s.getState()));
        row.put("package", mc.getPackageName());
        row.put("app", label(c, mc.getPackageName()));
        row.put("title", title(m));
        row.put("subtitle", subtitle(m));
        row.put("position_ms", s.getPosition() < 0 ? -1L : s.getPosition());
        row.put("position_at_ms", wallAt);
        row.put("speed", (double) s.getPlaybackSpeed());
        row.put("duration_ms", duration);
        row.put("actions", actions);
        return row;
    }

    /** The place in the list of the session to show, or -1. */
    private static int pick(List<MediaController> controllers) {
        List<NowPick.Session> seen = new ArrayList<>();
        for (MediaController mc : controllers) {
            PlaybackState s = mc.getPlaybackState();
            seen.add(new NowPick.Session(s == null ? NowPick.NONE : s.getState(), s == null ? 0 : s.getLastPositionUpdateTime(),
                    !title(mc.getMetadata()).isEmpty()));
        }
        return NowPick.pick(seen);
    }

    /**
     * Moves what /now shows by `by` ms and leaves it playing or paused as it was. Answers ok with from_ms and to_ms, or
     * ok=false with an error: nothing_playing, no_seek_to (the app doesn't take it) or unknown_position. ok means the
     * app was asked; Android gives no answer from it, so the new position shows in /now.
     */
    static Bundle seek(Context c, long by) {
        Bundle out = new Bundle();
        out.putBoolean("ok", false);
        List<MediaController> controllers = sessions(c);
        int at = pick(controllers);
        MediaController mc = at < 0 ? null : controllers.get(at);
        PlaybackState s = mc == null ? null : mc.getPlaybackState();
        if (s == null) { out.putString("error", "nothing_playing"); return out; }
        out.putString("package", mc.getPackageName());
        if ((s.getActions() & PlaybackState.ACTION_SEEK_TO) == 0) { out.putString("error", "no_seek_to"); return out; }
        MediaMetadata m = mc.getMetadata();
        long duration = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long from = NowPick.position(s.getState(), s.getPosition(), s.getLastPositionUpdateTime(), s.getPlaybackSpeed(),
                SystemClock.elapsedRealtime(), duration);
        if (from < 0) { out.putString("error", "unknown_position"); return out; }
        long to = NowPick.seekTarget(from, by, duration);
        mc.getTransportControls().seekTo(to);
        out.putBoolean("ok", true);
        out.putLong("from_ms", from);
        out.putLong("to_ms", to);
        return out;
    }

    static JSONObject json(Map<String, Object> row) {
        JSONObject o = new JSONObject();
        try {
            for (Map.Entry<String, Object> v : row.entrySet()) o.put(v.getKey(), v.getValue() == null ? JSONObject.NULL : v.getValue());
        } catch (JSONException e) {
            throw new IllegalStateException(e);   // only for NaN and infinities
        }
        return o;
    }

    private static String title(MediaMetadata m) {
        if (m == null) return "";
        String t = m.getString(MediaMetadata.METADATA_KEY_TITLE);
        if (t == null || t.trim().isEmpty()) t = m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        return t == null ? "" : t.trim();
    }

    /** The artist, or for a series the episode as the app words it. */
    private static String subtitle(MediaMetadata m) {
        if (m == null) return null;
        for (String key : new String[]{MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, MediaMetadata.METADATA_KEY_ALBUM}) {
            String v = m.getString(key);
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return null;
    }

    static String label(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        try { return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))); }
        catch (PackageManager.NameNotFoundException gone) { return pkg; }
    }
}
