package dev.salih.tvhome;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Which media session is "now playing" when several apps have one: Android keeps sessions of apps left paused in the
 * background. Android-free, so launcher/test.sh runs it. State numbers are PlaybackState's.
 */
final class NowPick {
    static final int NONE = 0, STOPPED = 1, PAUSED = 2, PLAYING = 3, FAST_FORWARDING = 4, REWINDING = 5, BUFFERING = 6,
            ERROR = 7, CONNECTING = 8, SKIPPING_TO_PREVIOUS = 9, SKIPPING_TO_NEXT = 10, SKIPPING_TO_QUEUE_ITEM = 11;

    /** One session as the picker sees it. changedAt: when its state last changed, on one clock for all sessions. */
    static final class Session {
        final int state; final long changedAt; final boolean hasTitle;
        Session(int state, long changedAt, boolean hasTitle) { this.state = state; this.changedAt = changedAt; this.hasTitle = hasTitle; }
    }

    /** The chosen session's controller, with the state it was chosen by. */
    static final class Choice<C, S> {
        final C controller; final S state;
        Choice(C controller, S state) { this.controller = controller; this.state = state; }
    }

    private NowPick() { }

    /**
     * The session to show, or null for "nothing playing". Each state is read once and handed back with the choice: an
     * app can end its session at any moment, and a second read would then answer null for a session just seen playing.
     */
    static <C, S> Choice<C, S> choose(List<C> controllers, Function<C, S> stateOf, BiFunction<C, S, Session> describe) {
        List<S> states = new ArrayList<>();
        List<Session> seen = new ArrayList<>();
        for (C c : controllers) {
            S state = stateOf.apply(c);
            states.add(state);
            seen.add(describe.apply(c, state));
        }
        int at = pick(seen);
        return at < 0 ? null : new Choice<>(controllers.get(at), states.get(at));
    }

    /**
     * The index of the session to show, or -1 for "nothing playing". One that plays (or is about to: buffering, seeking,
     * skipping) wins over a paused one; among equals the latest change wins, and on a tie the first in the list, which
     * is Android's own order (its most recent active session first). A paused session counts only while it shows a
     * title; stopped, errored and empty sessions never do.
     */
    static int pick(List<Session> sessions) {
        int best = -1, bestRank = 0;
        for (int i = 0; i < sessions.size(); i++) {
            Session s = sessions.get(i);
            int rank = rank(s);
            if (rank == 0) continue;
            if (rank > bestRank || (rank == bestRank && s.changedAt > sessions.get(best).changedAt)) { best = i; bestRank = rank; }
        }
        return best;
    }

    private static int rank(Session s) {
        if (active(s.state)) return 2;
        return s.state == PAUSED && s.hasTitle ? 1 : 0;
    }

    /** Playing, or moving towards playing. */
    static boolean active(int state) {
        return state == PLAYING || state == BUFFERING || state == FAST_FORWARDING || state == REWINDING || state == CONNECTING
                || state == SKIPPING_TO_PREVIOUS || state == SKIPPING_TO_NEXT || state == SKIPPING_TO_QUEUE_ITEM;
    }

    /** The name the panel reads. */
    static String stateName(int state) {
        switch (state) {
            case PLAYING: return "playing";
            case PAUSED: return "paused";
            case BUFFERING: case CONNECTING: return "buffering";
            case FAST_FORWARDING: return "fast_forwarding";
            case REWINDING: return "rewinding";
            case SKIPPING_TO_PREVIOUS: case SKIPPING_TO_NEXT: case SKIPPING_TO_QUEUE_ITEM: return "skipping";
            case STOPPED: return "stopped";
            case ERROR: return "error";
            default: return "none";
        }
    }

    /** Where playback is at `now`: the session reports the position only at changes and runs on with the clock between. */
    static long position(int state, long position, long updatedAt, float speed, long now, long duration) {
        if (position < 0) return -1;
        long pos = position;
        if (state == PLAYING && updatedAt > 0 && now > updatedAt) pos += (long) ((now - updatedAt) * speed);
        return duration > 0 ? Math.min(pos, duration) : pos;
    }

    /** Where a jump of `by` ms from `position` lands: never before the start, nor past the end when that is known (> 0). */
    static long seekTarget(long position, long by, long duration) {
        long end = duration > 0 ? duration : Long.MAX_VALUE;
        if (by > 0 && by > end - position) return end;   // compared this way round, a huge `by` can't overflow
        return Math.max(0, position + by);
    }
}
