package dev.salih.tvhome;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The apps Home shows and the dock's order, for Home itself and for the panel's /apps. */
final class Apps {
    private static final String DOCK = "dock";

    private Apps() { }

    /** One activity per TV app, without the ones config.xml hides (Home's own settings always stay). */
    static List<ResolveInfo> launchable(Context c) {
        PackageManager pm = c.getPackageManager();
        Set<String> hidden = new HashSet<>(Arrays.asList(c.getResources().getStringArray(R.array.hidden_apps)));
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        List<ResolveInfo> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
            String pkg = ri.activityInfo.packageName;
            boolean ourSettings = ri.activityInfo.name.equals(SettingsActivity.class.getName());
            if ((hidden.contains(pkg) && !ourSettings) || !seen.add(pkg)) continue;
            list.add(ri);
        }
        return list;
    }

    /** Dock order as arranged: what the owner arranged on the TV, else the list in config.xml. */
    static List<String> arranged(Context c) {
        String saved = c.getSharedPreferences(Sky.PREFS, Context.MODE_PRIVATE).getString(DOCK, null);
        if (saved != null) return new ArrayList<>(Arrays.asList(saved.split(",")));
        return new ArrayList<>(Arrays.asList(c.getResources().getStringArray(R.array.dock_apps)));
    }

    static void saveArranged(Context c, List<String> pkgs) {
        c.getSharedPreferences(Sky.PREFS, Context.MODE_PRIVATE).edit().putString(DOCK, String.join(",", pkgs)).apply();
        Panel.changed("apps");
    }

    static boolean byUse(Context c) { return c.getSharedPreferences(Sky.PREFS, Context.MODE_PRIVATE).getBoolean(Usage.PREF, false); }

    /**
     * The dock as Home shows it: the arranged apps that are installed, sorted by opens when the owner chose that (ties
     * keep the arranged order). Empty when none of them is installed; Home then shows the first apps of the grid.
     */
    static List<String> dock(Context c, Set<String> installed, Map<String, Integer> opens) {
        List<String> order = new ArrayList<>();
        for (String pkg : arranged(c)) if (installed.contains(pkg)) order.add(pkg);
        if (byUse(c)) Collections.sort(order, (x, y) -> opens.getOrDefault(y, 0) - opens.getOrDefault(x, 0));
        return order;
    }
}
