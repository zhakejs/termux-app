package com.termux.app.aistudio;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;

import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Jembatan @JavascriptInterface ('TermuxAIBridge') antara WebView AI dan TerminalSession.
 */
public class AiTerminalBridge {

    public interface Listener {
        void onAiResponseReceived(String tabKey, String phaseMode, String fullText, String codeBlock, String lang);
        void onManualCodeRequested(String code, String lang);
        void onModelsDetected(String tabKey, List<String> models);
        void onWebInputMissing(String tabKey);
        void onCommandBlocked(String reason, String snippet);
        void onTerminalExitCode(int exitCode, String terminalTailLog, boolean allowAutoHeal);
        void onTerminalStatus(String badge, String message);
    }

    public interface OriginValidator {
        boolean isTrustedOrigin();
    }

    private static final long POLL_FAST_MS = 800L;
    private static final long POLL_SLOW_MS = 1500L;
    private static final int FAST_POLL_STEPS = 35;
    private static final int MAX_POLL_CYCLES = 180;

    private final TermuxActivity mActivity;
    private final Listener mListener;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mIoExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean mKilled = new AtomicBoolean(false);

    private OriginValidator mOriginValidator;
    private Runnable mActivePollTask;
    private int mPollCounter = 0;
    private String mLastExecutedCode = "";

    public AiTerminalBridge(TermuxActivity activity, Listener listener) {
        this.mActivity = activity;
        this.mListener = listener;
    }

    public void setOriginValidator(OriginValidator validator) {
        this.mOriginValidator = validator;
    }

    public void armForMission() {
        mKilled.set(false);
        cancelPoll();
    }

    public void triggerKillSwitch() {
        mKilled.set(true);
        cancelPoll();
        mMainHandler.post(() -> {
            final TerminalSession session = mActivity.getCurrentSession();
            if (session != null && session.isRunning() && session.getPid() > 0) {
                mIoExecutor.execute(() -> session.write("\u0003\u0003\n"));
            }
        });
    }

    private void runIfTrustedOrigin(Runnable action) {
        mMainHandler.post(() -> {
            if (mOriginValidator != null && !mOriginValidator.isTrustedOrigin()) {
                if (mListener != null) {
                    mListener.onCommandBlocked("Akses JS Bridge dari domain tidak tepercaya ditolak.", "");
                }
                return;
            }
            action.run();
        });
    }

    @JavascriptInterface
    public void onAiResponseCompleted(final String tabKey, final String phaseMode,
                                      final String fullText, final String codeBlock, final String lang) {
        if (mKilled.get()) return;
        runIfTrustedOrigin(() -> {
            if (mKilled.get()) return;
            if (mListener != null) {
                mListener.onAiResponseReceived(tabKey, phaseMode, fullText, codeBlock, lang);
            }
        });
    }

    @JavascriptInterface
    public void onManualRunCode(final String rawCode, final String lang) {
        runIfTrustedOrigin(() -> {
            if (mListener != null) {
                mListener.onManualCodeRequested(rawCode, lang);
            }
        });
    }

    @JavascriptInterface
    public void onModelsDetected(final String tabKey, final String jsonArrayStr) {
        final List<String> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(jsonArrayStr);
            for (int i = 0; i < arr.length(); i++) {
                String item = arr.optString(i, "").trim();
                if (!item.isEmpty()) list.add(item);
            }
        } catch (Exception ignored) {}

        runIfTrustedOrigin(() -> {
            if (mListener != null) {
                mListener.onModelsDetected(tabKey, list);
            }
        });
    }

    @JavascriptInterface
    public void onWebInputMissing(final String tabKey) {
        runIfTrustedOrigin(() -> {
            if (mListener != null) {
                mListener.onWebInputMissing(tabKey);
            }
        });
    }

    public boolean executeInTerminal(String rawCode) {
        return executeInTerminal(rawCode, true);
    }

    public boolean executeInTerminal(String rawCode, final boolean allowAutoHeal) {
        final String cleaned = TerminalSecurityGuard.sanitizeCode(rawCode);
        if (cleaned.isEmpty()) return false;
        mLastExecutedCode = cleaned;

        String lowCmd = cleaned.toLowerCase();
        boolean isPkgInstall = lowCmd.contains("pkg install") || lowCmd.contains("pkg i ")
            || lowCmd.contains("pkg upgrade") || lowCmd.contains("apt install") || lowCmd.contains("apt upgrade");
        if (isPkgInstall && canFallbackToStockTermux()) {
            return executeInStockTermuxBackground(cleaned, allowAutoHeal);
        }

        String danger = TerminalSecurityGuard.findDangerReason(cleaned);
        if (danger != null) {
            if (mListener != null) mListener.onCommandBlocked(danger, cleaned);
            return false;
        }

        final TerminalSession session = mActivity.getCurrentSession();
        if (session == null || !session.isRunning() || session.getPid() <= 0) {
            if (mListener != null) {
                mListener.onTerminalStatus("NO_TTY", "Sesi Termux belum siap (tunggu prompt muncul).");
            }
            return false;
        }
        TerminalEmulator emu = session.getEmulator();
        if (emu != null && emu.isAlternateBufferActive()) {
            if (mListener != null) {
                mListener.onTerminalStatus("ALT_BUF", "Terminal sedang di editor layar penuh (nano/vim). Keluar dulu agar file aman.");
            }
            return false;
        }

        mKilled.set(false);
        cancelPoll();

        final String runId = String.valueOf(System.currentTimeMillis() % 100000);
        final String marker = "AISTUDIO_RUN_" + runId + "_EXIT_CODE:";
        final boolean useScriptFile = cleaned.contains("\n") || cleaned.length() > 512;

        if (mListener != null) mListener.onTerminalStatus("RUN", null);

        mIoExecutor.execute(() -> {
            String payload;
            if (useScriptFile) {
                try {
                    File homeDir = new File(TermuxConstants.TERMUX_HOME_DIR_PATH);
                    if (!homeDir.exists()) homeDir.mkdirs();
                    File scriptFile = new File(homeDir, ".aistudio_exec.sh");
                    StringBuilder sb = new StringBuilder();
                    sb.append("#!").append(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH).append("/bash\n");
                    if (!cleaned.contains("set -e") && !cleaned.contains("set +e")) {
                        sb.append("set -e\n");
                        sb.append("set -o pipefail 2>/dev/null || true\n");
                    }
                    sb.append(cleaned).append("\n");
                    try (FileOutputStream fos = new FileOutputStream(scriptFile)) {
                        fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                    }
                    scriptFile.setExecutable(true);
                    payload = "bash ~/.aistudio_exec.sh; printf '\\n" + marker + "%d\\n' $?\n";
                } catch (Exception e) {
                    mMainHandler.post(() -> {
                        if (mListener != null) {
                            mListener.onTerminalStatus("ERR_IO", "Gagal menulis ~/.aistudio_exec.sh: " + e.getMessage());
                        }
                    });
                    return;
                }
            } else {
                payload = "{\n" + cleaned + "\n}; printf '\\n" + marker + "%d\\n' $?\n";
            }

            if (mKilled.get()) return;
            session.write(payload);
            mMainHandler.post(() -> {
                if (!mKilled.get()) {
                    startExitCodeMonitor(marker, allowAutoHeal);
                }
            });
        });

        return true;
    }

    private void startExitCodeMonitor(final String markerPrefix, final boolean allowAutoHeal) {
        mPollCounter = 0;
        final Pattern pattern = Pattern.compile(Pattern.quote(markerPrefix) + "(\\d+)");

        mActivePollTask = new Runnable() {
            @Override
            public void run() {
                if (mKilled.get()) return;
                mPollCounter++;

                final String transcript = readFullTranscript();
                if (transcript != null && !transcript.isEmpty()) {
                    mIoExecutor.execute(() -> {
                        if (mKilled.get()) return;
                        Matcher m = pattern.matcher(transcript);
                        int foundCode = -1;
                        while (m.find()) {
                            try {
                                foundCode = Integer.parseInt(m.group(1));
                            } catch (NumberFormatException ignored) {}
                        }
                        if (foundCode >= 0) {
                            final int code = foundCode;
                            final String tail = extractTail(transcript, 30);
                            mMainHandler.post(() -> {
                                if (!mKilled.get() && mListener != null) {
                                    mListener.onTerminalExitCode(code, tail, allowAutoHeal);
                                }
                            });
                            return;
                        }
                        mMainHandler.post(() -> scheduleNextPoll(this));
                    });
                    return;
                }

                scheduleNextPoll(this);
            }
        };
        mMainHandler.postDelayed(mActivePollTask, POLL_FAST_MS);
    }

    private void scheduleNextPoll(Runnable task) {
        if (mKilled.get() || mActivePollTask != task) return;
        if (mPollCounter < MAX_POLL_CYCLES) {
            long delay = (mPollCounter < FAST_POLL_STEPS) ? POLL_FAST_MS : POLL_SLOW_MS;
            mMainHandler.postDelayed(task, delay);
        } else if (mListener != null) {
            mListener.onTerminalStatus("TIMEOUT", "Perintah masih berjalan di terminal / timeout deteksi exit code.");
        }
    }

    private String readFullTranscript() {
        try {
            TerminalSession session = mActivity.getCurrentSession();
            if (session == null) return null;
            TerminalEmulator emu = session.getEmulator();
            if (emu == null || emu.getScreen() == null) return null;
            if (emu.isAlternateBufferActive()) return null;
            return emu.getScreen().getTranscriptText();
        } catch (Throwable t) {
            return null;
        }
    }

    private String extractTail(String text, int maxLines) {
        String[] lines = text.split("\\r?\\n");
        int start = Math.max(0, lines.length - maxLines);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < lines.length; i++) {
            String ln = lines[i].trim();
            if (!ln.isEmpty()) sb.append(ln).append("\n");
        }
        return sb.toString().trim();
    }

    private void cancelPoll() {
        if (mActivePollTask != null) {
            mMainHandler.removeCallbacks(mActivePollTask);
            mActivePollTask = null;
        }
    }

    public String getLastExecutedCode() {
        return mLastExecutedCode;
    }

    public boolean canFallbackToStockTermux() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        return mActivity.checkSelfPermission("com.termux.permission.RUN_COMMAND") == PackageManager.PERMISSION_GRANTED;
    }

    public boolean executeInStockTermuxBackground(final String rawCode, final boolean allowAutoHeal) {
        final String cleaned = TerminalSecurityGuard.sanitizeCode(rawCode);
        if (cleaned.isEmpty() || !canFallbackToStockTermux()) return false;
        String danger = TerminalSecurityGuard.findDangerReason(cleaned);
        if (danger != null) {
            if (mListener != null) mListener.onCommandBlocked(danger, cleaned);
            return false;
        }
        try {
            final Context appCtx = mActivity.getApplicationContext();
            final int reqId = (int) (System.currentTimeMillis() & 0x7FFFFFFF);
            final String action = appCtx.getPackageName() + ".ACTION_STOCK_TERMUX_RESULT_" + reqId;
            final BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    try { appCtx.unregisterReceiver(this); } catch (Exception ignored) {}
                    if (mKilled.get()) return;
                    Bundle res = intent.getBundleExtra("result");
                    int code = res != null ? res.getInt("exitCode", -1) : -1;
                    String out = res != null ? res.getString("stdout", "") : "";
                    String err = res != null ? res.getString("stderr", "") : "";
                    String errMsg = res != null ? res.getString("errmsg", "") : "";
                    StringBuilder combined = new StringBuilder();
                    if (out != null && !out.trim().isEmpty()) combined.append(out.trim()).append("\n");
                    if (err != null && !err.trim().isEmpty()) combined.append(err.trim()).append("\n");
                    if (errMsg != null && !errMsg.trim().isEmpty()) combined.append(errMsg.trim()).append("\n");
                    final String text = combined.toString().trim();
                    final int finalCode = code;
                    mMainHandler.post(() -> {
                        if (mKilled.get() || mListener == null) return;
                        if (!text.isEmpty()) {
                            String preview = text.length() > 1200 ? text.substring(text.length() - 1200) : text;
                            mListener.onTerminalStatus("TERMUX_ASLI", "[Output Termux Asli]\n" + preview);
                        }
                        mListener.onTerminalExitCode(finalCode, text, allowAutoHeal);
                    });
                }
            };
            IntentFilter filter = new IntentFilter(action);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                appCtx.registerReceiver(receiver, filter);
            }

            Intent cbIntent = new Intent(action);
            cbIntent.setPackage(appCtx.getPackageName());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(appCtx, reqId, cbIntent, flags);

            Intent runIntent = new Intent("com.termux.RUN_COMMAND");
            runIntent.setClassName("com.termux", "com.termux.app.RunCommandService");
            runIntent.putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash");
            runIntent.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-lc", cleaned});
            runIntent.putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home");
            runIntent.putExtra("com.termux.RUN_COMMAND_BACKGROUND", true);
            runIntent.putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi);

            if (mListener != null) mListener.onTerminalStatus("FALLBACK", "Menjalankan di Termux asli (background)...");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appCtx.startForegroundService(runIntent);
            } else {
                appCtx.startService(runIntent);
            }
            return true;
        } catch (Exception e) {
            if (mListener != null) {
                mListener.onTerminalStatus("ERR_FB", "Gagal fallback ke Termux asli: " + e.getMessage());
            }
            return false;
        }
    }

    public void destroy() {
        mKilled.set(true);
        cancelPoll();
        mIoExecutor.shutdownNow();
    }
}
