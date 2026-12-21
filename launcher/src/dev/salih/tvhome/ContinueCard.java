package dev.salih.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Home's "Continue watching": a small chip with the latest entry, which opens into a card while focused. The card shows
 * one entry at a time, left/right for the others, OK opens it where it was left, a long press hides it. One view and one poster in memory however long the list is; nothing moves while idle.
 */
final class ContinueCard extends LinearLayout {
    private static final int POSTER_W = 128, POSTER_H = 72, CHIP_W = 46, CHIP_H = 26, MAX_POSTER_BYTES = 3 * 1024 * 1024;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final LinearLayout card, words;
    private final FrameLayout frame;
    private final ImageView poster;
    private final View bar;
    private final TextView heading, title, episode, left, count;
    private List<Entry> entries = new ArrayList<>();
    private int at;
    private volatile String shownPoster;   // read by the loader to skip what was paged past

    ContinueCard(Context c) {
        super(c);
        setOrientation(VERTICAL); setClipChildren(false); setClipToPadding(false); setVisibility(GONE);
        heading = text(13, 0xB3FFFFFF, false); heading.setText(R.string.continue_watching);
        heading.setShadowLayer(8f, 0f, 2f, 0x80000000);
        addView(heading);

        card = new LinearLayout(c); card.setGravity(Gravity.CENTER_VERTICAL);
        card.setId(View.generateViewId()); card.setFocusable(true); card.setClickable(true); card.setLongClickable(true);
        GradientDrawable background = new GradientDrawable(); background.setCornerRadius(dp(14)); background.setColor(0x8C0A0E1E); background.setStroke(Math.max(1, dp(1)), 0x1AFFFFFF); card.setBackground(background);
        LayoutParams cp = new LayoutParams(0, 0); cp.topMargin = dp(6);
        addView(card, cp);

        frame = new FrameLayout(c); frame.setBackgroundColor(0x26FFFFFF);   // glass too, seen while a poster loads
        frame.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(card.isFocused() ? 8 : 5)); }
        });
        frame.setClipToOutline(true);
        poster = new ImageView(c); poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(poster, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        bar = new View(c); bar.setBackgroundColor(0xFFFFFFFF);
        frame.addView(bar, new FrameLayout.LayoutParams(0, dp(3), Gravity.BOTTOM | Gravity.START));
        card.addView(frame);

        words = new LinearLayout(c); words.setOrientation(VERTICAL);
        title = text(16, 0xFFFFFFFF, true); episode = text(13, 0xCCFFFFFF, false); left = text(12, 0x99FFFFFF, false);
        words.addView(title); words.addView(episode); words.addView(left);
        card.addView(words);
        count = text(12, 0x99FFFFFF, false);
        LayoutParams np = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); np.setMarginStart(dp(10));
        card.addView(count, np);

        open(false);
        // Focus shows in the size alone: any lighter fill or edge reads as a white haze over the glass.
        card.setOnFocusChangeListener((v, f) -> {
            open(f);
            if (!f && at != 0 && !entries.isEmpty()) { at = 0; bind(); }   // the chip is always the latest one
            card.animate().cancel();
            card.setPivotX(0f); card.setPivotY(dp(f ? POSTER_H + 16 : CHIP_H + 12));
            card.setScaleX(f ? 0.85f : 1f); card.setScaleY(f ? 0.85f : 1f);
            if (f) card.animate().scaleX(1f).scaleY(1f).setDuration(180).start();
        });
        card.setOnKeyListener((v, code, e) -> {
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN) step(code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
            return true;
        });
        card.setOnClickListener(v -> { if (!Continue.open(getContext(), entries.get(at))) left.setText(R.string.could_not_open); });
        card.setOnLongClickListener(v -> { Continue.hide(getContext(), entries.get(at)); return true; });   // the list comes back without it
    }

    /** Where Up from the dock leads: by position alone, the tiles on the right would skip past it to the pills. */
    int focusId() { return card.getId(); }

    /** The tile that Down goes back to. */
    void setBelow(int id) { card.setNextFocusDownId(id); }

    /** The whole card, or the chip. */
    private void open(boolean whole) {
        int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
        card.setPadding(dp(whole ? 8 : 6), dp(whole ? 8 : 6), dp(14), dp(whole ? 8 : 6));
        ViewGroup.LayoutParams cp = card.getLayoutParams();
        cp.width = whole ? dp(400) : wrap; cp.height = dp(whole ? POSTER_H + 16 : CHIP_H + 12); card.setLayoutParams(cp);
        frame.setLayoutParams(new LayoutParams(posterWidth(whole), dp(whole ? POSTER_H : CHIP_H))); frame.invalidateOutline();
        LayoutParams wp = whole ? new LayoutParams(0, wrap, 1f) : new LayoutParams(wrap, wrap);
        wp.setMarginStart(dp(whole ? 12 : 9)); words.setLayoutParams(wp);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, whole ? 16 : 13); title.setMaxWidth(whole ? Integer.MAX_VALUE : dp(180));
        for (View v : new View[]{heading, left, count}) v.setVisibility(whole ? VISIBLE : GONE);
        episode.setVisibility(whole && episode.length() > 0 ? VISIBLE : GONE);
        progress(whole);
    }

    private int posterWidth(boolean whole) { return dp(whole ? POSTER_W : CHIP_W); }

    private void progress(boolean whole) {
        if (at >= entries.size()) return;
        ViewGroup.LayoutParams lp = bar.getLayoutParams();
        lp.width = Math.round(posterWidth(whole) * Math.max(0f, entries.get(at).progress())); lp.height = dp(whole ? 3 : 2);
        bar.setLayoutParams(lp);
    }

    /** Reads the list in the background and shows it; onEmpty runs if that takes the focused card away. */
    void refresh(Runnable onEmpty) {
        Context app = getContext().getApplicationContext();
        io.execute(() -> {
            List<Entry> fresh = Continue.entries(app);
            List<String> labels = new ArrayList<>();
            for (Entry e : fresh) labels.add(Continue.appLabel(app, e));
            dropOldPosters(app, fresh);
            post(() -> show(fresh, labels, onEmpty));
        });
    }

    private List<String> labels = new ArrayList<>();

    private void show(List<Entry> fresh, List<String> names, Runnable onEmpty) {
        // keep the entry being looked at while the card is focused; otherwise the newest one
        String current = card.isFocused() && at < entries.size() ? entries.get(at).id() : null;
        int was = at;
        entries = fresh; labels = names; at = 0;
        if (fresh.isEmpty()) {
            boolean focused = card.isFocused();
            setVisibility(GONE); card.setVisibility(GONE);   // the card's own too: Up looks only at that
            if (focused) onEmpty.run();
            return;
        }
        if (current != null) {
            at = Math.min(was, fresh.size() - 1);   // it was hidden: its neighbour takes its place
            for (int i = 0; i < fresh.size(); i++) if (fresh.get(i).id().equals(current)) at = i;
        }
        setVisibility(VISIBLE); card.setVisibility(VISIBLE);
        bind();
    }

    private void step(int by) {
        int to = at + by;
        if (to < 0 || to >= entries.size()) return;
        at = to;
        card.playSoundEffect(by < 0 ? SoundEffectConstants.NAVIGATION_LEFT : SoundEffectConstants.NAVIGATION_RIGHT);
        bind();
    }

    private void bind() {
        Entry e = entries.get(at);
        title.setText(e.title);
        String line = e.episodeLine();
        episode.setText(line); episode.setVisibility(line == null || !card.isFocused() ? GONE : VISIBLE);
        int min = e.minutesLeft();
        String time = min < 0 ? "" : " · " + (min < 60 ? getResources().getString(R.string.minutes_left, min)
                : getResources().getString(R.string.hours_left, min / 60, min % 60));
        left.setText(labels.get(at) + time);
        count.setText(entries.size() > 1 ? (at + 1) + "/" + entries.size() : "");
        progress(card.isFocused());
        if (e.poster != null && e.poster.equals(shownPoster)) return;
        shownPoster = e.poster; poster.setImageDrawable(null);
        if (e.poster == null) return;
        Context app = getContext().getApplicationContext();
        String src = e.poster; int width = dp(POSTER_W);
        io.execute(() -> {
            if (!src.equals(shownPoster)) return;   // already paged past
            Bitmap b = load(app, src, width);
            post(() -> {
                if (!src.equals(shownPoster)) return;
                poster.setImageBitmap(b); poster.setAlpha(0f); poster.animate().alpha(1f).setDuration(150).start();
            });
        });
    }

    private TextView text(int sp, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    // ---------- posters: downloaded once, kept while their entry is on the list ----------

    private static File posterDir(Context c) { return new File(c.getCacheDir(), "posters"); }
    private static String fileName(String src) { return Integer.toHexString(src.hashCode()) + "-" + src.length(); }

    private static void dropOldPosters(Context c, List<Entry> list) {
        Set<String> keep = new HashSet<>();
        for (Entry e : list) if (e.poster != null) keep.add(fileName(e.poster));
        File[] files = posterDir(c).listFiles();
        if (files != null) for (File f : files) if (!keep.contains(f.getName())) f.delete();
    }

    private static Bitmap load(Context c, String src, int width) {
        try {
            byte[] bytes;
            if (src.startsWith("http")) {
                File f = new File(posterDir(c), fileName(src));
                if (f.isFile()) bytes = Files.readAllBytes(f.toPath());
                else {
                    bytes = download(src);
                    posterDir(c).mkdirs();
                    try (FileOutputStream out = new FileOutputStream(f)) { out.write(bytes); }
                }
            } else bytes = read(c.getContentResolver().openInputStream(Uri.parse(src)));
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
            o.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(1, o.outWidth / width)));
            o.inJustDecodeBounds = false; o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        } catch (IOException | RuntimeException e) {
            Log.w("TvHomeContinue", "no poster", e);   // the card stays, with an empty frame
            return null;
        }
    }

    private static byte[] download(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(8000); h.setReadTimeout(8000);
        try {
            if (h.getResponseCode() != 200) throw new IOException("HTTP " + h.getResponseCode());
            return read(h.getInputStream());
        } finally {
            h.disconnect();
        }
    }

    private static byte[] read(InputStream source) throws IOException {
        if (source == null) throw new IOException("empty");
        try (InputStream in = source) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                if (out.size() > MAX_POSTER_BYTES) throw new IOException("too large");
            }
            return out.toByteArray();
        }
    }
}
