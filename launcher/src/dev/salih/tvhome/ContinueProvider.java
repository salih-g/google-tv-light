package dev.salih.tvhome;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Home's data for a tablet or script over ADB (docs/continue-watching.md, docs/panel.md): the continue-watching list
 * (/items), what is playing (/now), the apps (/apps) and the inputs (/inputs), plus hiding a continue-watching entry
 * and undoing that through `content call`. Behind the DUMP permission: the ADB shell holds it, ordinary apps can't get
 * it.
 */
public final class ContinueProvider extends ContentProvider {
    private static final String BASE = "content://dev.salih.tvhome.continue";
    static final Uri ITEMS = Uri.parse(BASE + "/items");
    private static final String[] COLUMNS = {"id", "package", "app", "title", "episode_title", "season", "episode",
            "position_ms", "duration_ms", "last_watched_ms", "poster", "intent_uri"};
    private static final String[] APP_COLUMNS = {"package", "component", "label", "dock", "icon"};
    private static final String[] INPUT_COLUMNS = {"id", "label", "kind", "power", "port", "current"};
    private static final int ICON_PX = 64;

    /** Runs whenever Home's process starts, whatever started it: the system log is kept from there on. */
    @Override public boolean onCreate() {
        SystemLog.start(getContext());
        return true;
    }

    /** `content read --uri content://dev.salih.tvhome.continue/log`: the last day of the system's log (SystemLog). */
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"/log".equals(uri.getPath()) || !"r".equals(mode)) throw new FileNotFoundException("only /log, to read: " + uri);
        LogStore store = SystemLog.store(getContext());
        return openPipeHelper(uri, "text/plain", null, null, (pipe, u, type, opts, arg) -> {
            try (FileOutputStream out = new FileOutputStream(pipe.getFileDescriptor())) {
                store.copyTo(out);
            } catch (IOException ignored) { /* the reader left */ }
        });
    }

    /** Projection "json" gives each row as one JSON object: titles may hold the ", " that `content query` separates with. */
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        String path = uri.getPath() == null ? "" : uri.getPath();
        Context c = getContext();
        String[] all;
        List<Map<String, Object>> rows = new ArrayList<>();
        long caller = Binder.clearCallingIdentity();   // other apps' data is read as this app, not as the shell
        try {
            switch (path) {
                case "/items":
                    all = COLUMNS;
                    for (Entry e : Continue.entries(c)) rows.add(row(c, e));
                    break;
                case "/now":
                    all = Now.COLUMNS;
                    rows.add(Now.snapshot(c, Now.sessions(c)));
                    break;
                case "/apps":
                    all = APP_COLUMNS;
                    rows.addAll(apps(c));
                    break;
                case "/inputs":
                    all = INPUT_COLUMNS;
                    rows.addAll(inputs(c));
                    break;
                default:
                    throw new IllegalArgumentException("unknown " + uri);
            }
        } finally {
            Binder.restoreCallingIdentity(caller);
        }
        String[] columns = projection == null ? all : projection;
        MatrixCursor out = new MatrixCursor(columns);
        for (Map<String, Object> row : rows) {
            Object[] cells = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) cells[i] = columns[i].equals("json") ? json(row) : row.get(columns[i]);
            out.addRow(cells);
        }
        return out;
    }

    /**
     * `content call --uri content://dev.salih.tvhome.continue --method hide|unhide --arg <id>`: hides a continue-watching
     * entry (as a long press on Home does) or brings a hidden one back. Answers ok=true, or ok=false when no entry has
     * that id. `--method seek --arg <signed ms>` moves what is playing (Now.seek). call() isn't covered by the provider's
     * permission in the manifest, so it checks DUMP itself.
     */
    @Override public Bundle call(String method, String arg, Bundle extras) {
        Context c = getContext();
        if (c.checkCallingPermission(android.Manifest.permission.DUMP) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("needs android.permission.DUMP");
        if (arg == null || arg.isEmpty()) throw new IllegalArgumentException("--arg <id or ms> is missing");
        Bundle out = new Bundle();
        long caller = Binder.clearCallingIdentity();
        try {
            switch (method) {
                case "hide": out.putBoolean("ok", Continue.hide(c, arg)); break;
                case "unhide": out.putBoolean("ok", Continue.unhide(c, arg)); break;
                case "seek": out = Now.seek(c, millis(arg)); break;
                default: throw new IllegalArgumentException("unknown method " + method + ": hide, unhide or seek");
            }
        } finally {
            Binder.restoreCallingIdentity(caller);
        }
        return out;
    }

    private static long millis(String arg) {
        try { return Long.parseLong(arg); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("--arg is milliseconds, like -10000 or 10000, not " + arg); }
    }

    /** Apps as Home's grid shows them; dock is the place in the dock from 0, or -1 for an app not in it. */
    private static List<Map<String, Object>> apps(Context c) {
        PackageManager pm = c.getPackageManager();
        List<ResolveInfo> found = Apps.launchable(c);
        Set<String> installed = new HashSet<>();
        for (ResolveInfo ri : found) installed.add(ri.activityInfo.packageName);
        Map<String, Integer> opens = Apps.byUse(c) ? Usage.opens(c) : new HashMap<>();
        List<String> dock = Apps.dock(c, installed, opens);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ResolveInfo ri : found) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("package", ri.activityInfo.packageName);
            row.put("component", ri.activityInfo.packageName + "/" + ri.activityInfo.name);
            row.put("label", String.valueOf(ri.loadLabel(pm)));
            row.put("dock", dock.indexOf(ri.activityInfo.packageName));
            row.put("icon", png(ri.loadIcon(pm)));
            rows.add(row);
        }
        rows.sort((a, b) -> String.valueOf(a.get("label")).compareToIgnoreCase(String.valueOf(b.get("label"))));
        return rows;
    }

    /** The app's square icon, ICON_PX across, as base64 PNG; null if it can't be drawn. */
    private static String png(Drawable d) {
        if (d == null) return null;
        try {
            Bitmap b = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(b);
            d.setBounds(0, 0, ICON_PX, ICON_PX);
            d.draw(canvas);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
            b.recycle();
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Inputs as Home's menu lists them; device power and the current input need Home's own ADB access (Cec). */
    private static List<Map<String, Object>> inputs(Context c) {
        Cec.refreshNow(c);
        List<Inputs.Input> list = Inputs.list(c);
        String current = Inputs.current(list);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Inputs.Input in : list) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", in.id);
            row.put("label", in.label);
            row.put("kind", in.kind == Inputs.Input.HDMI ? "hdmi" : in.kind == Inputs.Input.LIVE ? "live" : "av");
            row.put("power", POWER[in.power]);
            row.put("port", in.port);
            row.put("current", in.id.equals(current));
            rows.add(row);
        }
        return rows;
    }

    private static final String[] POWER = {"none", "empty", "plugged", "off", "on"};   // Inputs.Input's power, by value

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
