package dev.salih.tvhome;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which HDMI-CEC devices are plugged in and whether they are on. Android only gives this to system apps
 * (HdmiControlManager), and the public input state can't tell: this TCL reports an empty port and a device in
 * standby alike (CONNECTED_STANDBY) and a CEC device as CONNECTED even while it sleeps. The TV's own CEC service
 * knows, so the device list is read from `dumpsys hdmi_control` through the TV's own ADB (Adb, already allowed by
 * the user for Home settings), read-only, when the Inputs menu opens. Without ADB the menu shows "Connected" without on/off.
 */
final class Cec {
    static final class Device {
        final String name; final int type, power, port;
        Device(String name, int type, int power, int port) { this.name = name; this.type = type; this.power = power; this.port = port; }
        /** CEC device type 5: a soundbar or receiver on the ARC port, a speaker rather than something to watch. */
        boolean audioSystem() { return type == 5; }
        /** CEC power status: 0 on, 1 standby, 2 turning on, 3 turning off. */
        boolean on() { return power == 0 || power == 2; }
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // "CEC: logical_address: 0x04 device_type: 4 vendor_id: 524358 display_name: PlayStation 5 power_status: 1
    //  physical_address: 0x1000 port_id: 1"
    private static final Pattern LINE = Pattern.compile(
            "CEC: logical_address: 0x([0-9a-fA-F]+) device_type: (\\d+) .*?display_name: (.*?) power_status: (-?\\d+) .*?port_id: (-?\\d+)");
    // "TvInputHardwareInfo {id=1413744128, type=9, ... hdmi_port=1, ...}": the HDMI port behind an input id ending in HW<id>
    private static final Pattern HARDWARE = Pattern.compile("TvInputHardwareInfo \\{id=(\\d+), type=9,.*?hdmi_port=(\\d+)");
    // "mActiveRoutingPath: 0x1000": the physical address on screen; 0x0000 is the TV itself (an app, not an HDMI port)
    private static final Pattern ROUTING = Pattern.compile("mActiveRoutingPath: 0x([0-9a-fA-F]+)");
    private static volatile Map<String, Device> devices = new HashMap<>();   // by display name, last known
    private static volatile Map<String, Integer> ports = new HashMap<>();    // hardware id -> HDMI port, last known
    private static volatile int shownPort = -1;                              // HDMI port on screen; 0 = none, -1 = unknown

    private Cec() { }

    static Device byName(String name) { return name == null ? null : devices.get(name.trim()); }

    static java.util.Collection<Device> all() { return devices.values(); }

    /** The one known device, when there is exactly one (to pair it with the one CEC input whatever its name). */
    static Device only() {
        Map<String, Device> d = devices;
        return d.size() == 1 ? d.values().iterator().next() : null;
    }

    /** The HDMI port of a passthrough input id (".../HW1413744128"), or -1 when not known. */
    static int port(String inputId) {
        int at = inputId == null ? -1 : inputId.lastIndexOf("/HW");
        Integer p = at < 0 ? null : ports.get(inputId.substring(at + 3));
        return p == null ? -1 : p;
    }

    /** The HDMI port on screen: 0 when the TV shows an app or Home, -1 when not known. */
    static int shownPort() { return shownPort; }

    /** Re-reads the device list in the background, then runs `done` on the main thread if anything changed. */
    static void refresh(Context context, Runnable done) {
        Context c = context.getApplicationContext();
        if (!Adb.trusted(c)) return;   // never raise the debugging prompt from a menu
        IO.execute(() -> { if (read(c) && done != null) MAIN.post(done); });
    }

    /** The same, waiting for it; for the panel's /inputs, which runs off the main thread. False if nothing could be read. */
    static boolean refreshNow(Context context) {
        Context c = context.getApplicationContext();
        if (!Adb.trusted(c)) return false;
        try { return IO.submit(() -> { read(c); return true; }).get(); }
        catch (Exception e) { return false; }
    }

    /** True if the devices changed. Keeps the last known state when ADB isn't reachable. */
    private static boolean read(Context c) {
        Map<String, Device> found = new HashMap<>();
        Map<String, Integer> hw = new HashMap<>();
        int path;
        try (Adb adb = Adb.connect(c, 2000, null)) {
            String out = adb.shell("dumpsys hdmi_control | grep -E 'CEC: logical_address|mActiveRoutingPath';"
                    + " dumpsys tv_input | grep 'TvInputHardwareInfo {'");
            Matcher m = LINE.matcher(out);
            while (m.find()) {
                if (Integer.parseInt(m.group(2)) == 0) continue;   // device type 0 is the TV itself
                found.put(m.group(3).trim(), new Device(m.group(3).trim(), Integer.parseInt(m.group(2)),
                        Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5))));
            }
            Matcher h = HARDWARE.matcher(out);
            while (h.find()) hw.put(h.group(1), Integer.parseInt(h.group(2)));
            Matcher r = ROUTING.matcher(out);
            path = r.find() ? Integer.parseInt(r.group(1), 16) : -1;
        } catch (Exception e) {
            return false;
        }
        boolean changed = !sameAs(found);
        devices = found;
        ports = hw;
        shownPort = path < 0 ? -1 : path >> 12;   // 0x1000 is port 1; deeper addresses (0x1100) sit behind it
        return changed;
    }

    private static boolean sameAs(Map<String, Device> found) {
        Map<String, Device> old = devices;
        if (old.size() != found.size()) return false;
        for (Device d : found.values()) {
            Device o = old.get(d.name);
            if (o == null || o.power != d.power || o.port != d.port) return false;
        }
        return true;
    }
}
