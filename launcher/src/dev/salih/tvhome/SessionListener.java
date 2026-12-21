package dev.salih.tvhome;

import android.content.ComponentName;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Notes where a YouTube video was left (see Played). Android only shows an app's media session to a notification
 * listener, so this is one, but it overrides none of the notification callbacks: no notification is read, and no app's
 * session but YouTube's is followed. It writes when a video pauses, stops or gives way to the next, never on a timer.
 */
public final class SessionListener extends NotificationListenerService {
    private static final long MIN_WATCHED_MS = 30_000;      // a restart from zero must not wipe where it was left
    private static final long MIN_LENGTH_MS = 3 * 60_000;   // ads, Shorts and clips aren't something to continue

    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final List<Watched> watched = new ArrayList<>();
    private final MediaSessionManager.OnActiveSessionsChangedListener onChange = this::follow;
    private MediaSessionManager sessions;

    @Override public void onListenerConnected() {
        sessions = getSystemService(MediaSessionManager.class);
        ComponentName me = new ComponentName(this, SessionListener.class);
        sessions.addOnActiveSessionsChangedListener(onChange, me);
        follow(sessions.getActiveSessions(me));
    }

    @Override public void onListenerDisconnected() {
        if (sessions != null) sessions.removeOnActiveSessionsChangedListener(onChange);
        follow(null);
    }

    @Override public void onDestroy() {
        onListenerDisconnected();   // not guaranteed to have come first; nothing may save after the shutdown
        writer.shutdown();          // queued writes still finish
        super.onDestroy();
    }

    private void follow(List<MediaController> controllers) {
        for (Watched w : watched) w.stop();
        watched.clear();
        if (controllers == null) return;
        for (MediaController mc : controllers) if (mc.getPackageName().equals(Played.YOUTUBE)) watched.add(new Watched(mc));
    }

    private final class Watched extends MediaController.Callback {
        private final MediaController mc;
        private PlaybackState state;
        private MediaMetadata video;

        Watched(MediaController mc) {
            this.mc = mc; state = mc.getPlaybackState(); video = mc.getMetadata();
            mc.registerCallback(this);
        }

        void stop() {
            mc.unregisterCallback(this);
            if (playing(state)) save(position());
        }

        /** Saves on leaving "playing" and when the position falls back to the start: the next video is loading. */
        @Override public void onPlaybackStateChanged(PlaybackState now) {
            boolean was = playing(state);
            long before = position();
            state = now;
            if (was && !playing(now)) save(now != null && now.getPosition() > 0 ? now.getPosition() : before);
            else if (was && now.getPosition() < 5000 && before >= MIN_WATCHED_MS) save(before);
        }

        @Override public void onMetadataChanged(MediaMetadata now) {
            if (playing(state) && !title(now).equals(title(video))) save(position());
            video = now;
        }

        @Override public void onSessionDestroyed() {
            if (playing(state)) save(position());
            state = null;
        }

        /** The session reports the position only at changes; in between it runs on with the clock. */
        private long position() {
            if (state == null) return 0;
            long pos = state.getPosition();
            if (state.getState() == PlaybackState.STATE_PLAYING)
                pos += (long) ((SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
            return pos;
        }

        private void save(long pos) {
            if (video == null || title(video).isEmpty() || pos < MIN_WATCHED_MS) return;
            long length = video.getLong(MediaMetadata.METADATA_KEY_DURATION);
            if (length < MIN_LENGTH_MS) return;
            String title = title(video), channel = video.getString(MediaMetadata.METADATA_KEY_ARTIST);
            writer.execute(() -> Played.record(getApplicationContext(), title, channel, Math.min(pos, length), length));
        }
    }

    private static boolean playing(PlaybackState s) {
        return s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
    }

    private static String title(MediaMetadata m) {
        String t = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_TITLE);
        return t == null ? "" : t.trim();
    }
}
