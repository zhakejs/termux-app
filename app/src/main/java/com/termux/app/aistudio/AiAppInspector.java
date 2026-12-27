package com.termux.app.aistudio;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * Menginspeksi APK terakhir yang sedang dibuka di foreground (via UsageStatsManager)
 * dan menangkap log error terbaru (logcat) untuk dianalisa AI secara otomatis.
 */
public final class AiAppInspector {

    public static class Snapshot {
        public final String packageName;
        public final String appLabel;
        public final String errorLog;
        public final boolean hasLogAccess;

        public Snapshot(String packageName, String appLabel, String errorLog, boolean hasLogAccess) {
            this.packageName = packageName;
            this.appLabel = appLabel;
            this.errorLog = errorLog;
            this.hasLogAccess = hasLogAccess;
        }
    }

    private AiAppInspector() {}

    public static boolean hasUsageStatsPermission(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return false;
        AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
        if (appOps == null) return false;
        int mode;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mode = appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.getPackageName()
            );
        } else {
            mode = appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.getPackageName()
            );
        }
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    /**
     * Panggil dari background thread. Mengambil APK foreground terakhir (selain Termux AI Studio & launcher)
     * beserta potongan logcat error terbaru jika READ_LOGS tersedia.
     */
    public static Snapshot captureLastOpenedApp(Context context) {
        String pkg = findLastForegroundPackage(context);
        String label = resolveAppLabel(context, pkg);
        String logs = captureRecentErrorLogs(pkg);
        boolean hasLogs = !logs.isEmpty();
        return new Snapshot(pkg, label, logs, hasLogs);
    }

    private static String findLastForegroundPackage(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return "";
        UsageStatsManager usm = (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) return "";

        long end = System.currentTimeMillis();
        long start = end - (5 * 60 * 1000L);
        UsageEvents events = usm.queryEvents(start, end);
        if (events == null) return "";

        String myPkg = context.getPackageName();
        String lastPkg = "";
        UsageEvents.Event ev = new UsageEvents.Event();
        while (events.hasNextEvent()) {
            events.getNextEvent(ev);
            int type = ev.getEventType();
            boolean isForeground = (type == UsageEvents.Event.MOVE_TO_FOREGROUND)
                || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && type == UsageEvents.Event.ACTIVITY_RESUMED);
            if (!isForeground) continue;

            String p = ev.getPackageName();
            if (p == null || p.isEmpty() || p.equals(myPkg)) continue;
            if (p.contains("launcher") || p.equals("com.android.systemui") || p.equals("com.miui.home")) {
                continue;
            }
            lastPkg = p;
        }
        return lastPkg;
    }

    private static String resolveAppLabel(Context context, String packageName) {
        if (packageName == null || packageName.isEmpty()) return "(Tidak terdeteksi)";
        try {
            PackageManager pm = context.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(packageName, 0);
            CharSequence lbl = pm.getApplicationLabel(ai);
            return lbl != null ? lbl.toString() : packageName;
        } catch (Exception e) {
            return packageName;
        }
    }

    private static String captureRecentErrorLogs(String targetPkg) {
        java.lang.Process proc = null;
        try {
            proc = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-t", "120", "*:E"});
            List<String> matched = new ArrayList<>();
            List<String> general = new ArrayList<>();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String t = line.trim();
                    if (t.isEmpty() || t.startsWith("---------")) continue;
                    if (targetPkg != null && !targetPkg.isEmpty() && t.contains(targetPkg)) {
                        matched.add(t);
                    } else if (t.contains("AndroidRuntime") || t.contains("FATAL") || t.contains("Exception")) {
                        general.add(t);
                    }
                }
            }
            List<String> pick = !matched.isEmpty() ? matched : general;
            int from = Math.max(0, pick.size() - 25);
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < pick.size(); i++) {
                sb.append(pick.get(i)).append("\n");
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "";
        } finally {
            if (proc != null) proc.destroy();
        }
    }
}
