package dev.salih.tvhome;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * YouTube videos watched on this TV, in a small file of this app. YouTube has Watch Next rows but doesn't keep them
 * current here (a month old when measured), so SessionListener reports what plays. The player tells the title, channel
 * and length but not the video, so its address is looked up once per video with a YouTube search.
 */
final class Played {
    static final String YOUTUBE = "com.google.android.youtube.tv";
    private static final String TAG = "TvHomeContinue";
    private static final int MAX = 40;
    private static final String SEARCH = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false&fields="
            + "contents.twoColumnSearchResultsRenderer.primaryContents.sectionListRenderer.contents.itemSectionRenderer"
            + ".contents.videoRenderer(videoId,title.runs.text,ownerText.runs.text,lengthText.simpleText)";

    private Played() { }

    private static AtomicFile file(Context c) { return new AtomicFile(new File(c.getFilesDir(), "played.json")); }

    static synchronized List<Entry> entries(Context c) {
        List<Entry> out = new ArrayList<>();
        JSONArray list = read(c);
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id");
            long pos = o.optLong("pos");
            out.add(new Entry(YOUTUBE, o.optString("title"), o.optString("channel"), null, null,
                    id.isEmpty() ? null : "https://i.ytimg.com/vi/" + id + "/mqdefault.jpg",
                    id.isEmpty() ? null : "https://www.youtube.com/watch?v=" + id + "&t=" + pos / 1000 + "s",
                    Entry.CONTINUE, o.optLong("time"), pos, o.optLong("dur")));
        }
        return out;
    }

    /** Puts the video on top of the list, then finds its address if it isn't known yet. Blocking: network. */
    static void record(Context c, String title, String channel, long positionMs, long durationMs) {
        try {
            if (!put(c, title, channel, positionMs, durationMs, null).isEmpty()) return;
            String id = find(title, channel, durationMs);
            if (id != null) put(c, title, channel, positionMs, durationMs, id);
            else Log.i(TAG, "no YouTube result matches what played");
        } catch (IOException | JSONException e) {
            Log.w(TAG, "played video not saved in full", e);   // without an address the card opens YouTube itself
        }
    }

    /** Returns the video's id, empty while unknown. */
    private static synchronized String put(Context c, String title, String channel, long pos, long dur, String id)
            throws IOException, JSONException {
        JSONArray old = read(c), list = new JSONArray();
        JSONObject now = new JSONObject().put("title", title).put("channel", channel == null ? "" : channel)
                .put("pos", pos).put("dur", dur).put("time", System.currentTimeMillis()).put("id", id == null ? "" : id);
        list.put(now);
        for (int i = 0; i < old.length() && list.length() < MAX; i++) {
            JSONObject o = old.getJSONObject(i);
            if (!Entry.fold(o.optString("title")).equals(Entry.fold(title))) list.put(o);
            else if (id == null && Math.abs(o.optLong("dur") - dur) <= 2000) now.put("id", o.optString("id"));
        }
        AtomicFile f = file(c);
        FileOutputStream out = f.startWrite();
        try {
            out.write(list.toString().getBytes(StandardCharsets.UTF_8));
            f.finishWrite(out);
        } catch (IOException e) {
            f.failWrite(out);
            throw e;
        }
        c.getContentResolver().notifyChange(ContinueProvider.ITEMS, null);
        return now.getString("id");
    }

    private static JSONArray read(Context c) {
        try {
            return new JSONArray(new String(file(c).readFully(), StandardCharsets.UTF_8));
        } catch (FileNotFoundException e) {
            return new JSONArray();   // nothing watched yet
        } catch (IOException | JSONException e) {
            Log.w(TAG, "history unreadable, starting over", e);
            return new JSONArray();
        }
    }

    private static String find(String title, String channel, long durationMs) throws IOException, JSONException {
        JSONObject client = new JSONObject().put("clientName", "WEB").put("clientVersion", "2.20240801.00.00")
                .put("hl", Locale.getDefault().getLanguage());
        byte[] body = new JSONObject().put("context", new JSONObject().put("client", client)).put("query", title)
                .put("params", "EgIQAQ==").toString().getBytes(StandardCharsets.UTF_8);   // params: videos only
        HttpURLConnection h = (HttpURLConnection) new URL(SEARCH).openConnection();
        try {
            h.setConnectTimeout(8000); h.setReadTimeout(8000); h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json");
            h.getOutputStream().write(body);
            if (h.getResponseCode() != 200) throw new IOException("YouTube search: HTTP " + h.getResponseCode());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = h.getInputStream()) {
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            }
            JSONArray sections = new JSONObject(out.toString("UTF-8")).getJSONObject("contents")
                    .getJSONObject("twoColumnSearchResultsRenderer").getJSONObject("primaryContents")
                    .getJSONObject("sectionListRenderer").getJSONArray("contents");
            for (int i = 0; i < sections.length(); i++) {
                JSONObject section = sections.getJSONObject(i).optJSONObject("itemSectionRenderer");
                JSONArray items = section == null ? null : section.optJSONArray("contents");
                for (int j = 0; items != null && j < items.length(); j++) {
                    JSONObject v = items.getJSONObject(j).optJSONObject("videoRenderer");
                    if (v == null) continue;
                    JSONObject length = v.optJSONObject("lengthText");   // none on a live stream
                    if (length != null && Entry.sameVideo(title, channel, durationMs, runs(v, "title"), runs(v, "ownerText"),
                            length.optString("simpleText"))) return v.getString("videoId");
                }
            }
            return null;
        } finally {
            h.disconnect();
        }
    }

    private static String runs(JSONObject video, String field) {
        JSONObject o = video.optJSONObject(field);
        JSONArray runs = o == null ? null : o.optJSONArray("runs");
        StringBuilder b = new StringBuilder();
        for (int i = 0; runs != null && i < runs.length(); i++) b.append(runs.optJSONObject(i).optString("text"));
        return b.toString();
    }
}
