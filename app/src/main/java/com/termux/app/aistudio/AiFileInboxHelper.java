package com.termux.app.aistudio;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;

/**
 * Menerima file (.zip, skrip, dokumen, dll.) atau teks dari Share/Open-With Android
 * maupun File Picker internal, menyimpannya aman ke ~/inbox/, lalu menawarkan aksi cepat.
 */
public final class AiFileInboxHelper {

    public interface Callback {
        void runInTerminal(String command);
        void sendToAi(String prompt);
        void fillBossInput(String text);
    }

    private AiFileInboxHelper() {}

    public static void handleIncomingIntent(final TermuxActivity activity, final Intent intent, final Callback cb) {
        if (activity == null || intent == null || cb == null) return;
        String action = intent.getAction();
        if (action == null || Intent.ACTION_MAIN.equals(action)) return;

        if (Intent.ACTION_SEND.equals(action)) {
            Uri streamUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (streamUri == null && intent.getClipData() != null && intent.getClipData().getItemCount() > 0) {
                ClipData.Item item = intent.getClipData().getItemAt(0);
                if (item != null) streamUri = item.getUri();
            }
            if (streamUri != null) {
                intent.setAction(Intent.ACTION_MAIN);
                importUri(activity, streamUri, cb);
                return;
            }
            CharSequence sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (sharedText != null && sharedText.toString().trim().length() > 0) {
                final String text = sharedText.toString().trim();
                intent.setAction(Intent.ACTION_MAIN);
                showSharedTextDialog(activity, text, cb);
            }
        } else if (Intent.ACTION_VIEW.equals(action)) {
            Uri dataUri = intent.getData();
            if (dataUri != null) {
                intent.setAction(Intent.ACTION_MAIN);
                importUri(activity, dataUri, cb);
            }
        }
    }

    public static void importUri(final TermuxActivity activity, final Uri uri, final Callback cb) {
        if (activity == null || uri == null || cb == null) return;
        activity.showToast("Mengimpor file ke ~/inbox/...", false);

        new Thread(() -> {
            try {
                String rawName = resolveDisplayName(activity.getContentResolver(), uri);
                String safeName = sanitizeFilename(rawName);
                File inboxDir = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, "inbox");
                if (!inboxDir.exists()) inboxDir.mkdirs();

                File dest = new File(inboxDir, safeName);
                long totalBytes = 0L;
                try (InputStream in = activity.getContentResolver().openInputStream(uri);
                     FileOutputStream out = new FileOutputStream(dest)) {
                    if (in == null) {
                        throw new IllegalStateException("Tidak bisa membaca stream file.");
                    }
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        totalBytes += n;
                    }
                }

                final File savedFile = dest;
                final long finalBytes = totalBytes;
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing()) {
                        showImportedFileDialog(activity, savedFile, finalBytes, cb);
                    }
                });
            } catch (final Exception e) {
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing()) {
                        activity.showToast("Gagal impor file: " + e.getMessage(), true);
                    }
                });
            }
        }).start();
    }

    private static void showImportedFileDialog(final TermuxActivity activity, final File file,
                                               long sizeBytes, final Callback cb) {
        final String name = file.getName();
        final String lower = name.toLowerCase(Locale.ROOT);
        final String absPath = file.getAbsolutePath();
        final String quotedPath = shellSingleQuote(absPath);
        final String sizeLabel = formatSize(sizeBytes);

        if (lower.endsWith(".zip")) {
            String rawBase = name.substring(0, name.length() - 4);
            final String baseName = rawBase.isEmpty() ? "extracted" : rawBase;
            final File extractDir = new File(file.getParentFile(), baseName);
            final String quotedDir = shellSingleQuote(extractDir.getAbsolutePath());

            final String[] actions = new String[] {
                "Ekstrak ke folder terminal saat ini ($PWD) + AI cek",
                "Ekstrak ke folder terminal saat ini ($PWD) saja",
                "Ekstrak ke folder baru (~/inbox/" + baseName + "/)",
                "Simpan saja di ~/inbox/" + name
            };

            new AlertDialog.Builder(activity)
                .setTitle("ZIP Diterima: " + name + " (" + sizeLabel + ")")
                .setItems(actions, (d, which) -> {
                    if (which == 0) {
                        cb.runInTerminal("(command -v unzip >/dev/null 2>&1 && unzip -o " + quotedPath + " || python3 -m zipfile -e " + quotedPath + " .)");
                        cb.sendToAi("File ZIP " + name + " baru saja diekstrak ke folder kerja terminal saat ini. "
                            + "Cek hasilnya (git status / ls) dan bantu lanjutkan atau push ke GitHub jika siap.");
                    } else if (which == 1) {
                        cb.runInTerminal("(command -v unzip >/dev/null 2>&1 && unzip -o " + quotedPath + " || python3 -m zipfile -e " + quotedPath + " .)");
                        activity.showToast("Mengekstrak " + name + " ke folder saat ini...", false);
                    } else if (which == 2) {
                        cb.runInTerminal("mkdir -p " + quotedDir + " && (command -v unzip >/dev/null 2>&1 && unzip -o " + quotedPath
                            + " -d " + quotedDir + " || python3 -m zipfile -e " + quotedPath + " " + quotedDir + ") && cd " + quotedDir + " && ls -la");
                        activity.showToast("Mengekstrak ke ~/inbox/" + baseName + "/", false);
                    } else {
                        cb.runInTerminal("ls -lh " + quotedPath);
                        activity.showToast("Tersimpan di ~/inbox/" + name, false);
                    }
                })
                .setNegativeButton("Tutup", null)
                .show();
            return;
        }

        final String[] actions = new String[] {
            "Simpan & suruh AI baca / kerjakan",
            "Salin ke folder terminal saat ini ($PWD)",
            "Simpan saja di ~/inbox/" + name
        };

        new AlertDialog.Builder(activity)
            .setTitle("File Diterima: " + name + " (" + sizeLabel + ")")
            .setItems(actions, (d, which) -> {
                if (which == 0) {
                    cb.sendToAi("Saya baru saja mengimpor file ke " + absPath
                        + " (" + sizeLabel + "). Baca/periksa file ini dan bantu analisa atau terapkan.");
                } else if (which == 1) {
                    cb.runInTerminal("cp -f " + quotedPath + " . && ls -lh " + shellSingleQuote(name));
                    activity.showToast("Disalin ke folder terminal saat ini.", false);
                } else {
                    cb.runInTerminal("ls -lh " + quotedPath);
                    activity.showToast("Tersimpan di ~/inbox/" + name, false);
                }
            })
            .setNegativeButton("Tutup", null)
            .show();
    }

    private static void showSharedTextDialog(final TermuxActivity activity, final String text, final Callback cb) {
        String preview = text.length() > 300 ? text.substring(0, 300) + "\n..." : text;
        new AlertDialog.Builder(activity)
            .setTitle("Teks Diterima untuk AI Studio")
            .setMessage(preview)
            .setPositiveButton("Kirim ke AI", (d, w) -> cb.sendToAi(text))
            .setNeutralButton("Tempel di Input", (d, w) -> cb.fillBossInput(text))
            .setNegativeButton("Batal", null)
            .show();
    }

    private static String resolveDisplayName(ContentResolver cr, Uri uri) {
        String name = null;
        Cursor cursor = null;
        try {
            cursor = cr.query(uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = cursor.getString(idx);
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        if (name == null || name.trim().isEmpty()) {
            String last = uri.getLastPathSegment();
            if (last != null && !last.trim().isEmpty()) {
                int slash = last.lastIndexOf('/');
                name = slash >= 0 ? last.substring(slash + 1) : last;
            }
        }
        if (name == null || name.trim().isEmpty()) {
            name = "imported_" + System.currentTimeMillis();
        }
        return name;
    }

    private static String sanitizeFilename(String raw) {
        String clean = raw.replaceAll("[^a-zA-Z0-9._-]", "_");
        while (clean.startsWith(".")) {
            clean = clean.substring(1);
        }
        if (clean.isEmpty()) {
            clean = "imported_" + System.currentTimeMillis();
        }
        if (clean.length() > 120) {
            clean = clean.substring(clean.length() - 120);
        }
        return clean;
    }

    private static String shellSingleQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0));
    }
}
