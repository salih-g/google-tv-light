# Continue watching

Home's card and anything that reads the TV over ADB (a tablet panel, a script) use the same list: what was left
half-watched in the TV's apps, newest first, at most 8. No root.

## Turn it on (once)

```bash
.venv/bin/python -I tvclean.py check --fix --yes
```

It grants the launcher `READ_TV_LISTINGS` (other apps' Watch Next rows) and lets it follow the apps' media sessions
(`cmd notification allow_listener dev.salih.tvhome/dev.salih.tvhome.SessionListener`; Android files this under
notification access, the launcher reads no notifications). TCL's `APP_AUTO_START` must be allowed too; the command
checks it.

## Read the list

```bash
adb shell content query --uri content://dev.salih.tvhome.continue/items --projection json
```

One line per entry, `Row: <n> json={...}`. Drop everything up to the first `json=` and parse the rest. An empty list
prints `No result found.` Without `--projection json` the same fields come as `name=value` pairs, which can't be split
safely because titles contain `, `.

| Field | |
|---|---|
| `id` | 16 hex digits for app + title; stays the same as a series moves on to the next episode |
| `package`, `app` | the app's package and its name |
| `title` | series, film or video |
| `episode_title`, `season`, `episode` | text or null; for YouTube `episode_title` is the channel |
| `position_ms`, `duration_ms` | 0 = the app didn't say |
| `last_watched_ms` | Unix time in milliseconds |
| `poster` | wide picture, usually https; null while unknown |
| `intent_uri` | the app's own link to the entry (`Intent.parseUri`); null = opens the app |

## Open an entry where it was left

```bash
adb shell am start -n dev.salih.tvhome/.OpenActivity --es id <id>
```

The launcher opens the link, so nothing has to be quoted for the shell. With the screen off, send
`input keyevent KEYCODE_WAKEUP` first. An id that is no longer on the list opens nothing and logs a line under
`TvHomeContinue`.

Both are behind Android's `DUMP` permission: the ADB shell holds it, apps installed on the TV can't get it.

To hide an entry or undo that over ADB, and for what else a wall panel can read, see [panel.md](panel.md).

## Where the entries come from

- **Watch Next** (`TvContract.WatchNextPrograms`), written by the apps themselves. Seen on the TCL 50C645 in December
  2026: Disney+, Netflix, Prime Video, HBO Max, Apple TV and Nuvio.
- **YouTube** writes Watch Next rows too, but they were a month old on this TV and running its own update job didn't
  refresh them. So the launcher notes the title, channel, length and position when a video pauses, stops or gives way to
  the next one. The player doesn't say which video it is; its address comes from one YouTube search per video with
  the title, accepted only when the length and the title or channel agree. YouTube's search has no public contract:
  if it changes, the card opens YouTube instead of the video.

Left out: anything 95% watched, older than 90 days, or marked "new" or "watchlist" (promotions), YouTube videos under
three minutes, and what was hidden with a long press, until it is watched again. Music apps aren't followed.
