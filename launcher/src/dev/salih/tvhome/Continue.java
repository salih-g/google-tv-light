package dev.salih.tvhome;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.util.Log;

import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What to continue watching: the rows apps publish to the TV's Watch Next table plus the YouTube history (Played), and
 * opening one where it was left. READ_TV_LISTINGS (granted over ADB) shows every app's rows, but only without a
 * selection and with the columns named.
 */
final class Continue {
    private static final String TAG = "TvHomeContinue", HIDDEN = "continue_hidden", PERMISSION = "android.permission.READ_TV_LISTINGS";
    private static final String[] COLUMNS = {"package_name", "title", "episode_title", "season_display_number", "episode_display_number",
            "poster_art_uri", "thumbnail_uri", "intent_uri", "watch_next_type", "last_engagement_time_utc_millis",
            "last_playback_position_millis", "duration_millis"};

    private Continue() { }

    static boolean allowed(Context c) { return c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED; }

    /** Newest first. Reads another app's database: call off the main thread where it matters. */
    static List<Entry> entries(Context c) {
        List<Entry> all = Played.entries(c);
        if (allowed(c)) try (Cursor q = c.getContentResolver().query(TvContract.WatchNextPrograms.CONTENT_URI, COLUMNS, null, null, null)) {
            while (q != null && q.moveToNext())
                all.add(new Entry(q.getString(0), q.getString(1), q.getString(2), q.getString(3), q.getString(4),
                        q.isNull(6) ? q.getString(5) : q.getString(6),   // the thumbnail is the wide still, a poster can be upright
                        q.getString(7), q.getInt(8), q.getLong(9), q.getLong(10), q.getLong(11)));
        } catch (RuntimeException e) {   // whatever the TV's provider throws, Home still has to come up
            Log.w(TAG, "Watch Next not readable", e);
        }
        PackageManager pm = c.getPackageManager();
        return Entry.pick(all, System.currentTimeMillis(), hidden(c), pkg -> pm.getLeanbackLaunchIntentForPackage(pkg) != null);
    }

    static String appLabel(Context c, Entry e) {
        PackageManager pm = c.getPackageManager();
        try { return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(e.pkg, 0))); }
        catch (PackageManager.NameNotFoundException gone) { return e.pkg; }
    }

    /** Opens the entry in its app; the app itself when the entry has no address or the app refuses it. */
    static boolean open(Context c, Entry e) {
        try {
            Intent i = deepLink(e);
            if (i != null) { c.startActivity(i); return true; }
        } catch (URISyntaxException | ActivityNotFoundException | SecurityException refused) {
            Log.w(TAG, e.pkg + " did not take its own link", refused);
        }
        Intent app = c.getPackageManager().getLeanbackLaunchIntentForPackage(e.pkg);
        if (app == null) return false;
        c.startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        return true;
    }

    /** The link comes from another app's row, so it may only lead into that same app and carries no grants from us. */
    private static Intent deepLink(Entry e) throws URISyntaxException {
        if (e.intentUri == null || e.intentUri.isEmpty()) return null;
        Intent i = Intent.parseUri(e.intentUri, Intent.URI_INTENT_SCHEME);
        i.setSelector(null);
        if (i.getComponent() != null && !i.getComponent().getPackageName().equals(e.pkg)) i.setComponent(null);
        i.setPackage(e.pkg);
        i.removeFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    // ---------- hidden: key -> when; watching the title again brings it back ----------

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(HIDDEN, Context.MODE_PRIVATE); }

    private static Map<String, Long> hidden(Context c) {
        Map<String, Long> out = new HashMap<>();
        for (Map.Entry<String, ?> e : prefs(c).getAll().entrySet()) out.put(e.getKey(), (Long) e.getValue());
        return out;
    }

    static void hide(Context c, Entry e) {
        long now = System.currentTimeMillis();
        SharedPreferences.Editor edit = prefs(c).edit();
        List<String> old = new ArrayList<>();
        for (Map.Entry<String, Long> h : hidden(c).entrySet()) if (now - h.getValue() > Entry.MAX_AGE_MS) old.add(h.getKey());
        for (String key : old) edit.remove(key);   // its rows are past the age limit by now
        edit.putLong(e.key(), now).apply();
        c.getContentResolver().notifyChange(ContinueProvider.ITEMS, null);
    }

    /** Hides the entry with this id, as a long press on Home does; false if the list has no such entry. */
    static boolean hide(Context c, String id) {
        for (Entry e : entries(c)) if (e.id().equals(id)) { hide(c, e); return true; }
        return false;
    }

    /** Brings back an entry hidden by hand; false if none with this id is hidden. */
    static boolean unhide(Context c, String id) {
        SharedPreferences.Editor edit = prefs(c).edit();
        boolean found = false;
        for (String key : hidden(c).keySet()) if (Entry.idOf(key).equals(id)) { edit.remove(key); found = true; }
        if (!found) return false;
        edit.apply();
        c.getContentResolver().notifyChange(ContinueProvider.ITEMS, null);
        return true;
    }
}
