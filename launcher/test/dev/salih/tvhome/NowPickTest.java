package dev.salih.tvhome;

import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.Objects;

/** The now-playing rules, run on the computer by launcher/test.sh. */
public final class NowPickTest {
    private static int failed;

    private static NowPick.Session s(int state, long changedAt, boolean title) { return new NowPick.Session(state, changedAt, title); }

    private static void check(String what, Object want, Object got) {
        if (Objects.equals(want, got)) return;
        failed++;
        System.out.println("FAIL " + what + ": want " + want + ", got " + got);
    }

    public static void main(String[] args) {
        check("no sessions: nothing playing", -1, NowPick.pick(Collections.emptyList()));
        check("playing beats a newer pause", 1, NowPick.pick(Arrays.asList(
                s(NowPick.PAUSED, 900, true), s(NowPick.PLAYING, 100, true))));
        check("buffering counts as playing", 0, NowPick.pick(Arrays.asList(
                s(NowPick.BUFFERING, 100, false), s(NowPick.PAUSED, 900, true))));
        check("two playing: the latest change", 1, NowPick.pick(Arrays.asList(
                s(NowPick.PLAYING, 100, true), s(NowPick.PLAYING, 200, true))));
        check("tie: Android's order", 0, NowPick.pick(Arrays.asList(
                s(NowPick.PLAYING, 100, true), s(NowPick.PLAYING, 100, true))));
        check("only paused: the latest", 1, NowPick.pick(Arrays.asList(
                s(NowPick.PAUSED, 100, true), s(NowPick.PAUSED, 300, true))));
        check("a paused session with no title is nothing", -1, NowPick.pick(Arrays.asList(s(NowPick.PAUSED, 100, false))));
        check("stopped, error and none are nothing", -1, NowPick.pick(Arrays.asList(
                s(NowPick.STOPPED, 100, true), s(NowPick.ERROR, 200, true), s(NowPick.NONE, 300, true))));

        // The session ends right after the first read, so a second one would answer null (this crashed Home on 26 December).
        Iterator<Integer> reads = Arrays.asList(NowPick.PLAYING, null).iterator();
        NowPick.Choice<String, Integer> ending = NowPick.choose(Arrays.asList("youtube"), c -> reads.next(),
                (c, state) -> s(state == null ? NowPick.NONE : state, 100, true));
        check("a session that ends while being read keeps the state it was chosen by", NowPick.PLAYING, ending.state);
        NowPick.Choice<String, Integer> second = NowPick.choose(Arrays.asList("paused", "playing"),
                c -> c.equals("playing") ? NowPick.PLAYING : NowPick.PAUSED, (c, state) -> s(state, 100, true));
        check("the choice pairs the controller with its own state", Arrays.asList("playing", NowPick.PLAYING),
                Arrays.asList(second.controller, second.state));
        check("a session without a state is not chosen", null, NowPick.choose(Arrays.asList("empty"), c -> (Integer) null,
                (c, state) -> s(state == null ? NowPick.NONE : state, 0, true)));

        check("position runs on while playing", 15_000L, NowPick.position(NowPick.PLAYING, 10_000, 1_000, 1f, 6_000, 0));
        check("at double speed", 20_000L, NowPick.position(NowPick.PLAYING, 10_000, 1_000, 2f, 6_000, 0));
        check("stands still when paused", 10_000L, NowPick.position(NowPick.PAUSED, 10_000, 1_000, 0f, 6_000, 0));
        check("never past the end", 12_000L, NowPick.position(NowPick.PLAYING, 10_000, 1_000, 1f, 6_000, 12_000));
        check("unknown stays unknown", -1L, NowPick.position(NowPick.PLAYING, -1, 1_000, 1f, 6_000, 0));

        check("seek forward", 20_000L, NowPick.seekTarget(10_000, 10_000, 60_000));
        check("seek back", 5_000L, NowPick.seekTarget(15_000, -10_000, 60_000));
        check("seek stops at the start", 0L, NowPick.seekTarget(4_000, -10_000, 60_000));
        check("seek stops at the end", 60_000L, NowPick.seekTarget(55_000, 10_000, 60_000));
        check("seek with unknown length", 65_000L, NowPick.seekTarget(55_000, 10_000, 0));
        check("huge seeks don't overflow", Arrays.asList(60_000L, 0L), Arrays.asList(
                NowPick.seekTarget(10_000, Long.MAX_VALUE, 60_000), NowPick.seekTarget(10_000, Long.MIN_VALUE, 60_000)));

        check("names", Arrays.asList("playing", "paused", "buffering", "stopped", "none"), Arrays.asList(
                NowPick.stateName(NowPick.PLAYING), NowPick.stateName(NowPick.PAUSED), NowPick.stateName(NowPick.CONNECTING),
                NowPick.stateName(NowPick.STOPPED), NowPick.stateName(42)));

        if (failed > 0) { System.out.println(failed + " failed"); System.exit(1); }
        System.out.println("NowPickTest: all passed");
    }
}
