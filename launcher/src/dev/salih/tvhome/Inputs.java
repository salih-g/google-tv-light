package dev.salih.tvhome;

import android.content.Context;
import android.content.Intent;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The TV's inputs as Home's menu and the panel over ADB both show them, and switching to one. Devices first (on,
 * then off), then the empty ports, then Live TV. The public input state can't tell a sleeping device from an empty
 * port on this TCL (both CONNECTED_STANDBY on the port, and the CEC device's own input stays CONNECTED while it
 * sleeps), so a CEC device's power comes from Cec; a port with a CEC device behind it shows the device (its input
 * switches to the port and wakes it) instead of the bare port. A port whose only device is a soundbar is left out.
 */
final class Inputs {
    /**
     * kind: HDMI, another passthrough port (AV), or the Live TV app. power: ON/OFF for a device the TV knows by
     * HDMI-CEC, PLUGGED for a port with something in it but no power info, EMPTY for a port with nothing in it (or AV,
     * which has no hotplug detection), NONE for Live TV.
     */
    static final class Input {
        static final int HDMI = 0, OTHER = 1, LIVE = 2;
        static final int NONE = 0, EMPTY = 1, PLUGGED = 2, OFF = 3, ON = 4;
        static final String LIVE_ID = "live";
        final String id, label; final int icon, kind, power, port;   // port: HDMI port, -1 when not known
        Input(String id, String label, int icon, int kind, int power, int port) {
            this.id = id; this.label = label; this.icon = icon; this.kind = kind; this.power = power; this.port = port;
        }
        boolean device() { return power >= PLUGGED; }
    }

    private Inputs() { }

    static List<Input> list(Context c) {
        List<Input> list = new ArrayList<>();
        TvInputManager tim = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
        List<TvInputInfo> all = new ArrayList<>();
        if (tim != null) for (TvInputInfo t : tim.getTvInputList()) if (t.isPassthroughInput()) all.add(t);
        Set<String> parents = new HashSet<>();
        int children = 0;
        for (TvInputInfo t : all) if (t.getParentId() != null) { parents.add(t.getParentId()); children++; }
        Set<Integer> speakerPorts = new HashSet<>(), watchPorts = new HashSet<>();
        for (Cec.Device d : Cec.all()) (d.audioSystem() ? speakerPorts : watchPorts).add(d.port);
        speakerPorts.removeAll(watchPorts);
        for (TvInputInfo t : all) {
            final String id = t.getId();
            if (parents.contains(id)) continue;   // its CEC device stands for it
            CharSequence custom = t.loadCustomLabel(c), name = t.loadLabel(c); // custom = the name the owner gave the input (e.g. "PlayStation 5")
            String label = custom != null && custom.length() > 0 ? custom.toString() : name == null ? id : name.toString();
            boolean isHdmi = t.getType() == TvInputInfo.TYPE_HDMI;
            int power, port = Cec.port(id);
            if (t.getParentId() != null) {
                Cec.Device d = Cec.byName(name == null ? null : name.toString());
                if (d == null && children == 1) d = Cec.only();
                if (d != null && d.audioSystem()) continue;
                power = d == null ? Input.PLUGGED : d.on() ? Input.ON : Input.OFF;
                port = d != null ? d.port : Cec.port(t.getParentId());
            } else {
                if (speakerPorts.contains(port)) continue;   // the soundbar's ARC port: nothing to switch to
                int state;
                try { state = isHdmi ? tim.getInputState(id) : -1; } catch (RuntimeException e) { state = -1; }
                power = state == TvInputManager.INPUT_STATE_CONNECTED ? Input.PLUGGED : Input.EMPTY;
            }
            list.add(new Input(id, label, isHdmi ? R.drawable.ic_hdmi : R.drawable.ic_av, isHdmi ? Input.HDMI : Input.OTHER, power, port));
        }
        // Stable sort: devices on, then off/plugged, then empty ports; HDMI before AV within each, in the TV's order.
        Collections.sort(list, (a, b) -> a.power != b.power ? b.power - a.power : a.kind - b.kind);
        if (liveTv(c) != null) list.add(new Input(Input.LIVE_ID, c.getString(R.string.live_tv), R.drawable.ic_live_tv, Input.LIVE, Input.NONE, -1));
        return list;
    }

    /** The input on screen, or null when it is an app or Home, or when the TV didn't say. */
    static String current(List<Input> list) {
        int port = Cec.shownPort();
        if (port <= 0) return null;
        for (Input in : list) if (in.kind == Input.HDMI && in.port == port) return in.id;
        return null;
    }

    /** Switches to the input; false if the TV has no such input. */
    static boolean open(Context c, String id) {
        if (Input.LIVE_ID.equals(id)) {
            Intent live = liveTv(c);
            if (live == null) return false;
            c.startActivity(live.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        }
        boolean known = false;
        for (Input in : list(c)) if (in.id.equals(id)) known = true;
        if (!known) return false;
        Intent i = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(id)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (liveTv(c) != null) i.setPackage(c.getString(R.string.live_tv_package)); // the TV app renders passthrough inputs
        try { c.startActivity(i); } catch (RuntimeException e) {
            Intent picker = c.getPackageManager().getLaunchIntentForPackage(c.getString(R.string.input_picker_package));
            if (picker == null) return false;
            c.startActivity(picker.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        Panel.inputSwitched(c, id);
        return true;
    }

    private static Intent liveTv(Context c) {
        String pkg = c.getString(R.string.live_tv_package);
        Intent live = c.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        return live != null ? live : c.getPackageManager().getLaunchIntentForPackage(pkg);
    }
}
