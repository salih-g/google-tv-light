# The system's log

Home keeps the last 24 hours of Android's own log on the TV. Android holds only the last minutes in memory and loses
them when its system process crashes, so the lines that led to a crash can't be read afterwards. These can.

## Turn it on (once)

```bash
.venv/bin/python -I tvclean.py check --fix --yes
```

It grants the launcher `READ_LOGS`; Android restarts Home for it. Without the permission nothing is kept. To turn it
off: `adb shell pm revoke dev.salih.tvhome android.permission.READ_LOGS` (`check` then reports it as drift).

## Read it

```bash
adb exec-out content read --uri content://dev.salih.tvhome.continue/log > tv.log
```

Oldest line first, in `logcat -v threadtime` format; needs the ADB shell's `DUMP` permission. After a restart of Home
a few lines can be there twice. The log shows which apps ran and when: treat the file as private.

## What is kept

- The `system`, `events` and `crash` buffers. Not `main`, where the apps write: it is several times bigger, and the
  lines about processes being started, killed or lost are not in it.
- In Home's private storage, a file per half hour. A file is deleted once its last line is 24 hours old. All together
  stay under 64 MB: a very busy day keeps less than 24 hours. With under 300 MB free on the TV nothing is written.
- Recording starts with Home's process, so it goes on by itself after a restart or a crash.
