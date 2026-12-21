package dev.salih.tvhome;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The continue-watching list for a tablet or script over ADB (docs/continue-watching.md). Read-only, and behind the
 * DUMP permission: the ADB shell holds it, ordinary apps can't get it.
 */
public final class ContinueProvider extends ContentProvider {
    static final Uri ITEMS = Uri.parse("content://dev.salih.tvhome.continue/items");
    private static final String[] COLUMNS = {"id", "package", "app", "title", "episode_title", "season", "episode",
            "position_ms", "duration_ms", "last_watched_ms", "poster", "intent_uri"};

    @Override public boolean onCreate() { return true; }

    /** Projection "json" gives each row as one JSON object: titles may hold the ", " that `content query` separates with. */
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        if (!ITEMS.equals(uri)) throw new IllegalArgumentException("unknown " + uri);
        String[] columns = projection == null ? COLUMNS : projection;
        MatrixCursor out = new MatrixCursor(columns);
        Context c = getContext();
        long caller = Binder.clearCallingIdentity();   // the TV's own table is read as this app, not as the shell
        try {
            for (Entry e : Continue.entries(c)) {
                Map<String, Object> row = row(c, e);
                Object[] cells = new Object[columns.length];
                for (int i = 0; i < columns.length; i++) cells[i] = columns[i].equals("json") ? json(row) : row.get(columns[i]);
                out.addRow(cells);
            }
        } finally {
            Binder.restoreCallingIdentity(caller);
        }
        return out;
    }

    private static Map<String, Object> row(Context c, Entry e) {
        Object[] values = {e.id(), e.pkg, Continue.appLabel(c, e), e.title, e.episodeTitle, e.season, e.episode,
                e.positionMs, e.durationMs, e.watchedMs, e.poster, e.intentUri};
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < COLUMNS.length; i++) row.put(COLUMNS[i], values[i]);
        return row;
    }

    private static String json(Map<String, Object> row) {
        JSONObject o = new JSONObject();
        try {
            for (Map.Entry<String, Object> v : row.entrySet()) o.put(v.getKey(), v.getValue() == null ? JSONObject.NULL : v.getValue());
        } catch (JSONException e) {
            throw new IllegalStateException(e);   // only for NaN and infinities, which no column holds
        }
        return o.toString();
    }

    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
