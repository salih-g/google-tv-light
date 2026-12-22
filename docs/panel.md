# Wall panel data over ADB

What a tablet on the wall needs from the TV, read and changed through the launcher over ADB: what is playing, the
apps, the inputs, the continue-watching list (see [continue-watching.md](continue-watching.md)), and one stream of
changes. No root. Everything here is behind Android's `DUMP` permission: the ADB shell holds it, apps installed on the
TV can't get it.

## Turn it on (once)

The same setup as continue watching:

```bash
.venv/bin/python -I tvclean.py check --fix --yes
```

`/now` and the change stream need the launcher's session listener allowed
(`cmd notification allow_listener dev.salih.tvhome/dev.salih.tvhome.SessionListener`). Without it `/now` always says
`"state":"none"`, and there is no stream socket: connecting fails at once (dadb: the stream is refused; `nc` through
`adb forward`: the connection closes right away).

Device power and the current input in `/inputs` come from the TV's HDMI-CEC service, which the launcher reads over its
own ADB connection to the TV. That works once Home's settings have done something over ADB on this TV and the TV
remembered the launcher's key. Without it `power` is `plugged` for a device, `current` is always `false`, and the soundbar's
port can't be recognized, so it shows up as a plugged port.

## Reads

All reads use `--projection json`: one line per row, `Row: <n> json={...}`. Drop everything up to the first `json=`
and parse the rest. An empty list prints `No result found.`

### What is playing: `/now`

```bash
adb shell content query --uri content://dev.salih.tvhome.continue/now --projection json
```

Always one row. Of all apps' media sessions it shows the one playing; if several play, the one that changed last; if
none plays, the last one paused that shows a title. Otherwise `state` is `none` and the rest is empty.

| Field | |
|---|---|
| `state` | `playing`, `paused`, `buffering`, `fast_forwarding`, `rewinding`, `skipping`, `stopped`, `error`, or `none` = nothing playing |
| `package`, `app` | the app's package and its name; null when `none` |
| `title` | null when `none`; can be `""` while an app loads |
| `subtitle` | artist, or the series or episode as the app words it; null when the app gives none |
| `position_ms` | where playback was at `position_at_ms`; -1 = unknown |
| `position_at_ms` | Unix time in milliseconds when the position was taken |
| `speed` | 1.0 while playing, 0.0 while paused; while `playing`, now = `position_ms + (now − position_at_ms) × speed` |
| `duration_ms` | 0 = unknown |
| `actions` | what the session takes: `play`, `pause`, `play_pause`, `stop`, `seek_to`, `fast_forward`, `rewind`, `next`, `previous` |

```
Row: 0 json={"state":"playing","package":"com.google.android.youtube.tv","app":"YouTube","title":"Yaprak Dökümü 21. Bölüm - Full Bölüm","subtitle":"Yaprak Dökümü","position_ms":770480,"position_at_ms":1798012345678,"speed":1,"duration_ms":5521000,"actions":["play","pause","seek_to","fast_forward","rewind","next","previous"]}
Row: 0 json={"state":"none","package":null,"app":null,"title":null,"subtitle":null,"position_ms":-1,"position_at_ms":0,"speed":0,"duration_ms":0,"actions":[]}
```

### Apps: `/apps`

```bash
adb shell content query --uri content://dev.salih.tvhome.continue/apps --projection json
```

The apps in Home's grid, A to Z: one per TV app, without the ones `hidden_apps` in `launcher/res/values/config.xml`
leaves out. Home's own settings are one of them.

| Field | |
|---|---|
| `package` | |
| `component` | `package/activity`; `adb shell am start -n <component>` opens it |
| `label` | the app's name |
| `dock` | place in Home's dock from 0, in the order Home shows it (by use when the owner chose that); -1 = not in the dock |
| `icon` | the app's square icon, 64×64 PNG in base64; null if it couldn't be drawn |

```
Row: 3 json={"package":"com.netflix.ninja","component":"com.netflix.ninja/com.netflix.ninja.MainActivity","label":"Netflix","dock":1,"icon":"iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAYAAACqaXHe..."}
```

The read takes about as long as `content query` itself (1.5–2 s on this TV).

### Inputs: `/inputs`

```bash
adb shell content query --uri content://dev.salih.tvhome.continue/inputs --projection json
```

The same list as Home's input menu and in the same order: devices that are on, then off or plugged, then empty
ports, then Live TV. A port with a CEC device behind it shows as the device. The soundbar's ARC port (HDMI 3) is left
out: there is nothing to switch to.

| Field | |
|---|---|
| `id` | the TV's input id, or `live` for Live TV; what `--es input` takes |
| `label` | the name given on the TV, else the device's CEC name, else the TV's name for the port |
| `kind` | `hdmi`, `av` or `live` |
| `power` | `on` / `off` (a CEC device), `plugged` (something is in the port, power unknown), `empty`, `none` (Live TV) |
| `port` | HDMI port number; -1 = unknown or not HDMI |
| `current` | true for the HDMI input on screen; all false while an app or Home is in front, or when it can't be known |

```
Row: 0 json={"id":"com.tcl.tvinput/.passthroughinput.TvPassThroughService/HDMI100004","label":"PlayStation 5","kind":"hdmi","power":"on","port":1,"current":false}
Row: 1 json={"id":"com.tcl.tvinput/.passthroughinput.TvPassThroughService/HW1413744384","label":"HDMI 2","kind":"hdmi","power":"empty","port":2,"current":false}
Row: 2 json={"id":"live","label":"Live TV","kind":"live","power":"none","port":-1,"current":false}
```

This read also reads CEC over the launcher's own ADB connection, so it can take a second longer than the others.

## Actions

Switch to an input (wakes a CEC device that is off):

```bash
adb shell am start -n dev.salih.tvhome/.OpenActivity --es input <id>
```

Input ids hold `/` and `.` but nothing the shell expands. An id that isn't on the list does nothing and logs a line
under `TvHomeInputs`. An activity, not a provider call, because Android lets an app open another app's screen only
from the front.

Hide a continue-watching entry, as a long press on Home does (Home's card follows), and undo that:

```bash
adb shell content call --uri content://dev.salih.tvhome.continue --method hide --arg <id>
```

```bash
adb shell content call --uri content://dev.salih.tvhome.continue --method unhide --arg <id>
```

`<id>` is the `id` from `/items`. Both print `Result: Bundle[{ok=true}]`, or `ok=false` when no entry has that id (for
`unhide`: none with that id is hidden). A hidden entry also comes back on its own once it is watched again.

Jump back or forward in what `/now` shows, by a signed number of milliseconds:

```bash
adb shell content call --uri content://dev.salih.tvhome.continue --method seek --arg -10000
```

The launcher works out where playback is at that moment, adds the number, keeps it between 0 and the video's length and
asks the app to go there. It stays playing or paused as it was. It takes a little over a second on this TV, most of it
`content` starting up.

| Result | |
|---|---|
| `Result: Bundle[{package=…, from_ms=17437, ok=true, to_ms=27437}]` | the app was asked to go to `to_ms`; the new position comes as a `now` line |
| `Result: Bundle[{ok=false, error=nothing_playing}]` | `/now` has `"state":"none"` |
| `Result: Bundle[{package=…, ok=false, error=no_seek_to}]` | the app doesn't take it: `seek_to` isn't in its `actions` |
| `Result: Bundle[{package=…, ok=false, error=unknown_position}]` | the app doesn't say where it is |
| `Error while accessing provider:…` and an `IllegalArgumentException` | `--arg` is missing or not a whole number |

The order of the fields in the bundle isn't fixed. Jumping to the very end finishes the video: YouTube then starts the
next one, even when it was paused. Tried with YouTube in December 2026; `cmd media_session dispatch rewind` and
`fast-forward` don't move it.

## Change stream

The launcher serves the stream on the abstract Unix socket `tvhome.panel`, reached through the ADB connection (ADB
service `localabstract:tvhome.panel`). Only the ADB shell's user (uid 2000) may connect; that is the user ADB's own
connections run as. Nothing goes to the system log.

```kotlin
val stream = dadb.open("localabstract:tvhome.panel")   // AdbStream: read lines from stream.source, write to stream.sink
```

From a computer, for a look:

```bash
adb forward tcp:7070 localabstract:tvhome.panel
```

```bash
nc localhost 7070
```

Lines are UTF-8 JSON, one per event, each ending in `\n`; every line has `kind` and `at` (Unix time in milliseconds).
They come from Android's own change notices, never from a timer.

**First lines.** On connecting, the client first gets the current state, in this order: `now` (the full snapshot),
`volume`, `screen`, then `{"changed":true}` lines for `input`, `apps` and `continue`. Read `/inputs`, `/apps` and
`/items` on those. After that only changes come. The first lines and the live ones are queued under the same lock,
so no change is lost between them or arrives out of order.

**Heartbeat.** The TV never sends anything on a timer (the launcher's rule; see CONTRIBUTING.md). The client sends a
line, an empty one is enough, every 15 s, and the launcher answers each with an empty line, in order with the other
lines. The client treats 40 s without any line as gone (the TV went to sleep without closing the connection) and
reconnects. The launcher closes a client that has sent nothing for 40 s, so a client that never sends a heartbeat is
dropped after 40 s.

**A slow or lost client.** Each client has its own queue of 256 lines and its own two threads; Home, the media
session callbacks and the other clients never wait for it. A client whose queue fills up, or that can't be written to
for 40 s, is closed; on reconnecting it gets the current state again. At most 4 clients at once: a fifth closes the
oldest, which is most likely a dead one.

**Cost on the TV.** With no client connected the stream is one thread waiting in `accept`; notices that arrive are
dropped at once, nothing is read or built, and there is no timer and no wake lock. With a client: its two threads, one
thread that reads the state and builds the lines (it ends after 30 s with nothing to do), and at most 256 queued lines
(about 150 KB at worst). Home's main thread only hands a notice over; it never builds JSON, writes to the socket or
waits for the lock.

To compare Home before and after an install (read-only):

```bash
adb shell 'ps -p $(pidof dev.salih.tvhome) -o PID,TCNT,RSS,TIME+,ELAPSED,NAME'
```

```bash
adb shell 'dumpsys meminfo dev.salih.tvhome | grep -E "TOTAL PSS|Java Heap|Native Heap"'
```

```bash
adb shell 'ps -T -p $(pidof dev.salih.tvhome) -o TID,TIME+,CMD | grep -E "panel|pool"'
```

`TCNT` is the thread count, `TIME+` the CPU time used since Home started (take it twice, some minutes apart, for a
rate). Home before this change, 19 h after start, idle on YouTube: 31 threads, RSS 61 MB, PSS 30 MB, 4:13 CPU time.

| `kind` | Fields | When |
|---|---|---|
| `now` | the whole `/now` row | a session starts, stops, pauses, seeks or changes title; sent only when something other than `position_at_ms` differs from the last one |
| `volume` | `level`, `max` (TV's music volume, 0–`max`), `muted` | the volume or mute changes |
| `screen` | `on` | the screen turns on or off |
| `input` | `current` (an input id) | Home or the panel switched to that input |
| `input` | `changed: true` | an input or its device changed state: read `/inputs` again |
| `apps` | `changed: true` | an app was installed, removed or updated, or the dock was rearranged |
| `continue` | `changed: true` | the continue-watching list changed, including hide and unhide: read `/items` again |

```
{"kind":"now","at":1798012345702,"state":"paused","package":"com.google.android.youtube.tv","app":"YouTube","title":"Yaprak Dökümü 21. Bölüm - Full Bölüm","subtitle":"Yaprak Dökümü","position_ms":771950,"position_at_ms":1798012345690,"speed":0,"duration_ms":5521000,"actions":["play","pause","seek_to","fast_forward","rewind","next","previous"]}
{"kind":"volume","at":1798012350011,"level":24,"max":100,"muted":false}
{"kind":"screen","at":1798012360000,"on":false}
{"kind":"input","at":1798012370000,"current":"com.tcl.tvinput/.passthroughinput.TvPassThroughService/HDMI100004"}
{"kind":"input","at":1798012371000,"changed":true}
{"kind":"apps","at":1798012380000,"changed":true}
{"kind":"continue","at":1798012390000,"changed":true}
```

A connection's first lines, then a heartbeat answer and a change:

```
{"kind":"now","at":1798012400100,"state":"playing","package":"com.google.android.youtube.tv","app":"YouTube","title":"Yaprak Dökümü 21. Bölüm - Full Bölüm","subtitle":"Yaprak Dökümü","position_ms":770480,"position_at_ms":1798012399870,"speed":1,"duration_ms":5521000,"actions":["play","pause","seek_to","fast_forward","rewind","next","previous"]}
{"kind":"volume","at":1798012400101,"level":24,"max":100,"muted":false}
{"kind":"screen","at":1798012400101,"on":true}
{"kind":"input","at":1798012400101,"changed":true}
{"kind":"apps","at":1798012400101,"changed":true}
{"kind":"continue","at":1798012400101,"changed":true}

{"kind":"volume","at":1798012421500,"level":26,"max":100,"muted":false}
```

Not in the stream: switching inputs with the TV's own remote or menu (the TV doesn't tell apps; read `/inputs`), and
a dock reordered by use (it changes as apps are opened).
