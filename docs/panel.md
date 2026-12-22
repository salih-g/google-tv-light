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
`"state":"none"` and no lines are written.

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

## Change stream

```bash
adb shell logcat -v raw -s TvHomePanel:I
```

One JSON line per change; every line has `kind` and `at` (Unix time in milliseconds). Lines come from Android's own
change notices, never from a timer. logcat first prints the lines still in the log buffer, then follows. Start it,
then read `/now` and the lists once, then read a list again after each `changed` line.

| `kind` | Fields | When |
|---|---|---|
| `now` | the whole `/now` row | a session starts, stops, pauses, seeks or changes title; written only when something differs from the last line |
| `volume` | `level`, `max` (TV's music volume, 0–`max`), `muted` | the volume or mute changes, and once when the launcher starts following sessions |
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

Not in the stream: switching inputs with the TV's own remote or menu (the TV doesn't tell apps; read `/inputs`), and
a dock reordered by use (it changes as apps are opened).
