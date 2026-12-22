package com.ola1de.novaprofiles;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Launchable apps in the current profile, for Lock/Hide/Clone pickers. */
final class Apps {

    static final class Entry {
        String pkg;
        String label;
        boolean system;
        Drawable icon;
    }

    private Apps() {
    }

    static List<Entry> launchable(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        Map<String, Entry> byPkg = new HashMap<>();
        for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
            String pkg = ri.activityInfo.packageName;
            if (byPkg.containsKey(pkg)) continue;
            Entry e = new Entry();
            e.pkg = pkg;
            CharSequence l = ri.loadLabel(pm);
            e.label = l != null && l.length() > 0 ? l.toString() : pkg;
            e.system = (ri.activityInfo.applicationInfo.flags
                    & ApplicationInfo.FLAG_SYSTEM) != 0;
            try {
                e.icon = ri.loadIcon(pm);
            } catch (Exception ignored) {
            }
            byPkg.put(pkg, e);
        }
        List<Entry> out = new ArrayList<>(byPkg.values());
        Collections.sort(out,
                (a, b) -> a.label.compareToIgnoreCase(b.label));
        return out;
    }

    static boolean matches(Entry e, String query) {
        if (query == null || query.trim().isEmpty()) return true;
        String q = query.trim().toLowerCase(java.util.Locale.US);
        return e.label.toLowerCase(java.util.Locale.US).contains(q)
                || e.pkg.toLowerCase(java.util.Locale.US).contains(q);
    }
}
