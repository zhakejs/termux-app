package com.termux.app.aistudio;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Installer native untuk .apk, .xapk, .apks, .apkm, dan .zip split-APK
 * menggunakan Android PackageInstaller.Session tanpa aplikasi pihak ketiga.
 */
public final class AiApkInstaller {

    private AiApkInstaller() {}

    public static boolean ensureInstallPermission(Activity activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(activity, "Aktifkan izin 'Pasang aplikasi tidak dikenal' dulu.", Toast.LENGTH_LONG).show();
            try {
                Intent perm = new Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())
                );
                activity.startActivity(perm);
            } catch (Exception ignored) {}
            return false;
        }
        return true;
    }

    public static void installFromUri(final Activity activity, final Uri uri) {
        if (activity == null || uri == null) return;
        if (!ensureInstallPermission(activity)) return;

        final String fileName = resolveFileName(activity, uri);
        final String lower = fileName.toLowerCase(Locale.US);
        final boolean isBundle = lower.endsWith(".xapk") || lower.endsWith(".apks")
            || lower.endsWith(".apkm") || lower.endsWith(".zip");

        Toast.makeText(activity, "Menyiapkan pemasangan: " + fileName + "...", Toast.LENGTH_SHORT).show();

        new Thread(() -> {
            PackageInstaller.Session session = null;
            try {
                PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams params =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                int sessionId = installer.createSession(params);
                session = installer.openSession(sessionId);

                int apkCount = 0;
                if (isBundle) {
                    try (InputStream raw = activity.getContentResolver().openInputStream(uri);
                         ZipInputStream zis = new ZipInputStream(raw)) {
                        ZipEntry entry;
                        byte[] buf = new byte[65536];
                        while ((entry = zis.getNextEntry()) != null) {
                            if (entry.isDirectory()) continue;
                            String eName = entry.getName();
                            if (eName == null || !eName.toLowerCase(Locale.US).endsWith(".apk")) continue;
                            String safeSplit = "split_" + apkCount + ".apk";
                            try (OutputStream out = session.openWrite(safeSplit, 0, -1)) {
                                int n;
                                while ((n = zis.read(buf)) > 0) {
                                    out.write(buf, 0, n);
                                }
                                session.fsync(out);
                            }
                            apkCount++;
                        }
                    }
                    if (apkCount == 0) {
                        session.abandon();
                        postToast(activity, "Tidak ada file .apk di dalam " + fileName);
                        return;
                    }
                } else {
                    try (InputStream in = activity.getContentResolver().openInputStream(uri);
                         OutputStream out = session.openWrite("base.apk", 0, -1)) {
                        if (in == null) {
                            session.abandon();
                            postToast(activity, "Gagal membaca file " + fileName);
                            return;
                        }
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                        }
                        session.fsync(out);
                        apkCount = 1;
                    }
                }

                final Context appCtx = activity.getApplicationContext();
                final String action = appCtx.getPackageName() + ".ACTION_APK_INSTALL_" + sessionId;
                final BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                            if (confirm != null) {
                                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                try {
                                    appCtx.startActivity(confirm);
                                } catch (Exception e) {
                                    postToast(activity, "Gagal membuka dialog install: " + e.getMessage());
                                }
                            }
                            return;
                        }
                        try { appCtx.unregisterReceiver(this); } catch (Exception ignored) {}
                        if (status == PackageInstaller.STATUS_SUCCESS) {
                            postToast(activity, "Berhasil dipasang: " + fileName);
                        } else {
                            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                            postToast(activity, "Install dibatalkan/gagal: " + (msg != null ? msg : ("kode " + status)));
                        }
                    }
                };

                IntentFilter filter = new IntentFilter(action);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    appCtx.registerReceiver(receiver, filter);
                }

                Intent callbackIntent = new Intent(action);
                callbackIntent.setPackage(appCtx.getPackageName());
                int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
                PendingIntent pi = PendingIntent.getBroadcast(appCtx, sessionId, callbackIntent, flags);
                session.commit(pi.getIntentSender());
                session.close();
                session = null;
            } catch (Exception e) {
                if (session != null) {
                    try { session.abandon(); } catch (Exception ignored) {}
                }
                postToast(activity, "Gagal pasang " + fileName + ": " + e.getMessage());
            }
        }).start();
    }

    private static String resolveFileName(Activity activity, Uri uri) {
        String name = "paket.apk";
        try (Cursor c = activity.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String n = c.getString(idx);
                    if (n != null && !n.trim().isEmpty()) name = n.trim();
                }
            }
        } catch (Exception ignored) {}
        return name;
    }

    private static void postToast(final Activity activity, final String msg) {
        activity.runOnUiThread(() -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show());
    }
}
