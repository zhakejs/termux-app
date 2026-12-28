package com.termux.app.aistudio;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;

import com.termux.app.TermuxActivity;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * State Machine misi Termux AI Studio (v3 Audited).
 */
public class MissionOrchestrator implements AiTerminalBridge.Listener {

    public interface UiCallback {
        void onStatusBadgeUpdate(String badgeText);
        void onRefreshTriggersRequested();
    }

    private static final int MAX_SELF_HEAL_RETRIES = 5;

    private final TermuxActivity mActivity;
    private final RoleRouterEngine mRouter;
    private final TermuxContextScanner mContextScanner;
    private final UnifiedChatViewManager mChatView;
    private final UiCallback mUiCallback;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mBgExecutor = Executors.newSingleThreadExecutor();

    private AiTabPoolManager mTabPool;
    private AiTerminalBridge mBridge;

    private String mBossGoal = "";
    private String mTermuxContextSnapshot = "";
    private String mPlannerTab = "";
    private String mPlannerDraft = "";
    private final StringBuilder mSidangFeedback = new StringBuilder();
    private final Queue<String> mAuditorQueue = new ArrayDeque<>();
    private int mSelfHealAttempt = 0;
    private boolean mTriedStockFallback = false;
    private volatile boolean mMissionActive = false;

    public MissionOrchestrator(TermuxActivity activity,
                               RoleRouterEngine router,
                               TermuxContextScanner contextScanner,
                               UnifiedChatViewManager chatView,
                               UiCallback uiCallback) {
        this.mActivity = activity;
        this.mRouter = router;
        this.mContextScanner = contextScanner;
        this.mChatView = chatView;
        this.mUiCallback = uiCallback;
    }

    public void attachEngines(AiTabPoolManager tabPool, AiTerminalBridge bridge) {
        this.mTabPool = tabPool;
        this.mBridge = bridge;
    }

    public void startBossMission(final String bossPrompt) {
        if (mTabPool == null || mBridge == null) return;

        mMissionActive = true;
        mBossGoal = bossPrompt;
        mPlannerTab = "";
        mPlannerDraft = "";
        mSidangFeedback.setLength(0);
        mAuditorQueue.clear();
        mSelfHealAttempt = 0;
        mTriedStockFallback = false;
        mBridge.armForMission();

        mChatView.addBossMessage(bossPrompt);
        final boolean sidangOn = mRouter.isSidangModeEnabled();
        final String activeModel = sidangOn ? mRouter.getPlannerModel() : mRouter.getExecutorModel();
        final String startPhase = sidangOn ? "PLAN" : "EXEC";
        setBadge(startPhase);
        mChatView.addSystemMessage(sidangOn
            ? ("Giliran 1 (Sidang): Memindai konteks & membangunkan " + activeModel + "...")
            : ("Mode Cepat: Memindai konteks & langsung eksekusi via " + activeModel + "..."));

        mBgExecutor.execute(() -> {
            final String snapshot = mContextScanner.buildCompactContext();
            mMainHandler.post(() -> {
                if (!mMissionActive) return;
                mTermuxContextSnapshot = snapshot;

                final String prompt = sidangOn
                    ? ("Kamu adalah Senior Linux & Termux Architect.\n"
                        + mTermuxContextSnapshot + "\n\n"
                        + "TUGAS BOSS: " + mBossGoal + "\n\n"
                        + "INSTRUKSI:\n"
                        + "1. Gunakan konteks di atas — JANGAN menyuruh instal ulang paket/tool yang sudah terpasang.\n"
                        + "2. DILARANG bertanya balik ke pengguna. Susun rencana teknis singkat dan draf perintah bash Termux yang aman (hanya perintah aman).")
                    : ("Kamu adalah Eksekutor Termux otomatis.\n"
                        + mTermuxContextSnapshot + "\n\n"
                        + "TUGAS BOSS: " + mBossGoal + "\n\n"
                        + "ATURAN WAJIB: Jawab HANYA dengan SATU blok kode ```bash ... ``` yang aman (hanya perintah aman) dan siap langsung dijalankan di Termux.");

                final String targetTab = mRouter.resolveTabForModel(activeModel);
                if (sidangOn) mPlannerTab = targetTab;
                final String targetDomModel = mRouter.resolveDomModelName(activeModel);
                final boolean targetDeepThink = mRouter.isDeepThinkModel(activeModel);
                mTabPool.wakeAndRun(targetTab, true, webView ->
                    webView.evaluateJavascript(
                        AiDomScriptRegistry.getDispatchPromptJs(
                            targetTab, targetDomModel, prompt, startPhase, targetDeepThink
                        ),
                        null
                    )
                );
            });
        });
    }

    public void stopEverything() {
        mMissionActive = false;
        mAuditorQueue.clear();
        if (mBridge != null) mBridge.triggerKillSwitch();
        if (mTabPool != null) mTabPool.stopActiveGeneration();
        setBadge("STOPPED");
        mChatView.addErrorMessage("KILL SWITCH", "Semua proses AI dan terminal (Ctrl+C) dihentikan.");
    }

    public void runExternalClipboardCode(String code) {
        if (mBridge == null) return;
        mChatView.addCodePreviewMessage("CLIPBOARD", code);
        mBridge.executeInTerminal(code, false);
    }

    @Override
    public void onAiResponseReceived(String tabKey, String phaseMode, String fullText, String codeBlock, String lang) {
        if (!mMissionActive) return;

        String senderLabel = AiTabPoolManager.getDisplayName(tabKey);
        if (AiTabPoolManager.TAB_GEMINI.equals(tabKey)) {
            senderLabel = "PLAN".equals(phaseMode) ? mRouter.getPlannerModel() : mRouter.getExecutorModel();
        } else if (AiTabPoolManager.TAB_DEEPSEEK.equals(tabKey) && mRouter.isDeepSeekR1Enabled()) {
            senderLabel = "DeepSeek DeepThink R1";
        }

        mChatView.addAiMessage(senderLabel, fullText, AiTabPoolManager.getAccentColor(tabKey));

        if ("PLAN".equals(phaseMode)) {
            mPlannerDraft = fullText;
            if (mRouter.isSidangModeEnabled()) {
                List<String> auditors = mRouter.getActiveAuditorQueue(mPlannerTab);
                if (!auditors.isEmpty()) {
                    mAuditorQueue.clear();
                    mAuditorQueue.addAll(auditors);
                    dispatchNextAuditor();
                    return;
                }
            }
            dispatchToFinalExecutor();
        } else if ("AUDIT".equals(phaseMode)) {
            mSidangFeedback.append("[").append(senderLabel).append("]:\n").append(fullText).append("\n\n");
            if (!mAuditorQueue.isEmpty()) {
                dispatchNextAuditor();
            } else {
                dispatchToFinalExecutor();
            }
        } else if ("EXEC".equals(phaseMode) || "HEAL".equals(phaseMode)) {
            if (codeBlock != null && !codeBlock.trim().isEmpty() && TerminalSecurityGuard.isShellLanguage(lang)) {
                mChatView.addCodePreviewMessage(senderLabel, codeBlock);
                if (codeBlock.contains("pkg ") || codeBlock.contains("apt ") || codeBlock.contains("pip ")) {
                    mContextScanner.invalidatePackageCache();
                }
                mBridge.executeInTerminal(codeBlock, true);
            } else {
                mMissionActive = false;
                setBadge("DONE");
                mChatView.addSystemMessage("Respons tidak berisi blok kode bash baru. Menunggu instruksi Boss.");
            }
        }
    }

    private void dispatchNextAuditor() {
        final String nextTab = mAuditorQueue.poll();
        if (nextTab == null) {
            dispatchToFinalExecutor();
            return;
        }
        String name = AiTabPoolManager.getDisplayName(nextTab);
        setBadge("SIDANG");
        mChatView.addSystemMessage("Sidang Koreksi: Menidurkan tab sebelumnya & membangunkan " + name + "...");

        String prevFb = mSidangFeedback.length() > 0
            ? ("\n\nCATATAN AUDITOR SEBELUMNYA:\n" + clipText(mSidangFeedback.toString(), 1500))
            : "";
        final String auditPrompt =
            "Kamu adalah Pengaudit Keamanan & Bug Linux Termux dalam rapat tim AI.\n"
            + mTermuxContextSnapshot + "\n\n"
            + "TUGAS BOSS: " + mBossGoal + "\n\n"
            + "DRAF DARI PERENCANA:\n" + clipText(mPlannerDraft, 2600) + prevFb + "\n\n"
            + "ATURAN WAJIB: DILARANG bertanya balik ke pengguna. Jika ada detail kecil belum disebut, pilih asumsi paling aman. "
            + "Berikan komentar singkat, temukan bug/error di Android Termux, dan tuliskan koreksi kode konkret.";

        final boolean deepThink = AiTabPoolManager.TAB_DEEPSEEK.equals(nextTab) && mRouter.isDeepSeekR1Enabled();
        mTabPool.wakeAndRun(nextTab, true, webView ->
            webView.evaluateJavascript(
                AiDomScriptRegistry.getDispatchPromptJs(nextTab, "", auditPrompt, "AUDIT", deepThink),
                null
            )
        );
    }

    private void dispatchToFinalExecutor() {
        final String execModel = mRouter.getExecutorModel();
        setBadge("EXEC");
        mChatView.addSystemMessage("Finalisasi Estafet: Mengirim hasil sidang ke " + execModel + " untuk eksekusi...");

        StringBuilder sb = new StringBuilder();
        sb.append("Kamu adalah Eksekutor Termux. Gabungkan rencana dan hasil koreksi tim AI berikut.\n");
        sb.append(mTermuxContextSnapshot).append("\n\n");
        sb.append("TUGAS BOSS: ").append(mBossGoal).append("\n\n");
        sb.append("RENCANA AWAL:\n").append(mPlannerDraft).append("\n\n");
        if (mSidangFeedback.length() > 0) {
            sb.append("KOMENTAR & KOREKSI SIDANG AI LAIN:\n").append(mSidangFeedback).append("\n");
        }
        sb.append("ATURAN WAJIB: DILARANG bertanya balik ke pengguna. Jawab HANYA dengan SATU blok kode ```bash ... ``` yang sudah dikoreksi, aman (hanya perintah aman), dan siap langsung dijalankan di Termux.");

        final String execTab = mRouter.resolveTabForModel(execModel);
        final String execDomModel = mRouter.resolveDomModelName(execModel);
        final boolean execDeepThink = mRouter.isDeepThinkModel(execModel);
        final String finalPrompt = sb.toString();
        mTabPool.wakeAndRun(execTab, true, webView ->
            webView.evaluateJavascript(
                AiDomScriptRegistry.getDispatchPromptJs(
                    execTab, execDomModel, finalPrompt, "EXEC", execDeepThink
                ),
                null
            )
        );
    }

    @Override
    public void onManualCodeRequested(final String code, final String lang) {
        if (code == null || code.trim().isEmpty()) return;
        String preview = code.length() > 350 ? code.substring(0, 350) + "\n..." : code;
        new AlertDialog.Builder(mActivity)
            .setTitle("Jalankan Kode di Terminal?")
            .setMessage(preview)
            .setPositiveButton("Jalankan", (d, w) -> {
                mChatView.addCodePreviewMessage("MANUAL", code);
                mBridge.executeInTerminal(code, false);
            })
            .setNegativeButton("Batal", null)
            .show();
    }

    @Override
    public void onModelsDetected(String tabKey, List<String> models) {
        if (AiTabPoolManager.TAB_GEMINI.equals(tabKey) && !models.isEmpty()) {
            mRouter.saveDetectedGeminiModels(models);
            mChatView.addSystemMessage("Terdeteksi " + models.size() + " model aktif di akun Gemini Anda.");
            mActivity.showToast("Model terdeteksi: " + models.size() + " model.", false);
        }
    }

    @Override
    public void onWebInputMissing(String tabKey) {
        setBadge("LOGIN?");
        mChatView.addErrorMessage("PERLU LOGIN",
            "Kotak input " + AiTabPoolManager.getDisplayName(tabKey)
            + " tidak ditemukan. Ketuk [Web/Login] di atas untuk login akun resmi terlebih dahulu.");
    }

    @Override
    public void onCommandBlocked(String reason, String snippet) {
        setBadge("BLOCKED");
        mChatView.addErrorMessage("KEAMANAN", "Perintah diblokir: " + reason + (snippet.isEmpty() ? "" : "\n" + snippet));
        mActivity.showToast("Perintah berbahaya diblokir!", true);
    }

    @Override
    public void onTerminalExitCode(int exitCode, String terminalTailLog, boolean allowAutoHeal) {
        if (mUiCallback != null) mUiCallback.onRefreshTriggersRequested();

        if (exitCode == 0) {
            mSelfHealAttempt = 0;
            if (allowAutoHeal) mMissionActive = false;
            setBadge("OK (0)");
            mChatView.addSystemMessage("Terminal selesai sukses (EXIT_CODE:0).");
            return;
        }

        if (!allowAutoHeal || !mMissionActive) {
            setBadge("ERR (" + exitCode + ")");
            mChatView.addErrorMessage("TERMINAL", "Eksekusi manual/clipboard berhenti dengan EXIT_CODE:" + exitCode + ".");
            return;
        }

        String lowTail = terminalTailLog == null ? "" : terminalTailLog.toLowerCase();
        boolean needsStockFallback = exitCode == 127
            || lowTail.contains("command not found")
            || lowTail.contains("unable to locate package")
            || lowTail.contains("cannot locate symbol")
            || lowTail.contains("no such file or directory")
            || (lowTail.contains("pkg") && lowTail.contains("error"));
        if (needsStockFallback && !mTriedStockFallback
                && mBridge.canFallbackToStockTermux()
                && !mBridge.getLastExecutedCode().isEmpty()) {
            mTriedStockFallback = true;
            setBadge("ASLI");
            mChatView.addSystemMessage("Fallback Otomatis: Gagal di Termux AI Studio (EXIT:" + exitCode
                + "), meneruskan ke Termux asli di background...");
            if (mBridge.executeInStockTermuxBackground(mBridge.getLastExecutedCode(), true)) {
                return;
            }
        }

        if (mSelfHealAttempt >= MAX_SELF_HEAL_RETRIES) {
            mMissionActive = false;
            setBadge("FAIL");
            mChatView.addErrorMessage("SELF-HEAL STOP",
                "Gagal setelah " + MAX_SELF_HEAL_RETRIES + "x percobaan otomatis (EXIT_CODE:" + exitCode + "). Periksa terminal.");
            return;
        }

        mSelfHealAttempt++;
        setBadge("FIX #" + mSelfHealAttempt);

        List<String> healAuditors = mRouter.getActiveAuditorQueue(mRouter.resolveTabForModel(mRouter.getExecutorModel()));
        if (mRouter.isSidangModeEnabled() && !healAuditors.isEmpty()) {
            mPlannerDraft = "ERROR EKSEKUSI TERMINAL (EXIT_CODE:" + exitCode + ", Percobaan #" + mSelfHealAttempt + "/5)\n"
                + "KODE SEBELUMNYA:\n```bash\n" + mBridge.getLastExecutedCode() + "\n```\n"
                + "LOG ERROR:\n```\n" + terminalTailLog + "\n```";
            mSidangFeedback.setLength(0);
            mAuditorQueue.clear();
            mAuditorQueue.addAll(healAuditors);
            mChatView.addErrorMessage("SIDANG ERROR #" + mSelfHealAttempt,
                "EXIT_CODE:" + exitCode + " — Mengirim error ke semua AI Sidang untuk berpendapat & perbaikan bersama...");
            dispatchNextAuditor();
            return;
        }

        final String targetTab;
        final String targetModel;
        final boolean deepThink;
        if (mSelfHealAttempt <= 2) {
            String ex = mRouter.getExecutorModel();
            targetTab = mRouter.resolveTabForModel(ex);
            targetModel = mRouter.resolveDomModelName(ex);
            deepThink = mRouter.isDeepThinkModel(ex);
        } else if (mSelfHealAttempt <= 4 && mRouter.isAuditorEnabled(AiTabPoolManager.TAB_DEEPSEEK)) {
            targetTab = AiTabPoolManager.TAB_DEEPSEEK;
            targetModel = "";
            deepThink = mRouter.isDeepSeekR1Enabled();
        } else if (mSelfHealAttempt <= 4 && !mRouter.getActiveAuditorQueue().isEmpty()) {
            targetTab = mRouter.getActiveAuditorQueue().get(0);
            targetModel = "";
            deepThink = false;
        } else {
            String pl = mRouter.getPlannerModel();
            targetTab = mRouter.resolveTabForModel(pl);
            targetModel = mRouter.resolveDomModelName(pl);
            deepThink = mRouter.isDeepThinkModel(pl);
        }

        mChatView.addErrorMessage("AUTO-FIX #" + mSelfHealAttempt,
            "EXIT_CODE:" + exitCode + " — Mengoper log error ke "
            + (targetModel.isEmpty() ? AiTabPoolManager.getDisplayName(targetTab) : targetModel) + "...");

        final int attemptNum = mSelfHealAttempt;
        mBgExecutor.execute(() -> {
            final String freshContext = mContextScanner.buildCompactContext();
            mMainHandler.post(() -> {
                if (!mMissionActive) return;
                final String healPrompt =
                    "Perintah Termux sebelumnya gagal dengan EXIT_CODE:" + exitCode + " (Percobaan perbaikan #" + attemptNum + "/5).\n"
                    + freshContext + "\n\n"
                    + "LOG ERROR TERMINAL:\n```\n" + terminalTailLog + "\n```\n"
                    + "Analisa singkat errornya lalu berikan SATU blok kode ```bash ... ``` pengganti yang sudah diperbaiki dan aman.";

                mTabPool.wakeAndRun(targetTab, true, webView ->
                    webView.evaluateJavascript(
                        AiDomScriptRegistry.getDispatchPromptJs(targetTab, targetModel, healPrompt, "HEAL", deepThink),
                        null
                    )
                );
            });
        });
    }

    @Override
    public void onTerminalStatus(String badge, String message) {
        setBadge(badge);
        if (message != null && !message.isEmpty()) {
            mChatView.addSystemMessage(message);
        }
    }

    private static String clipText(String text, int maxLen) {
        if (text == null) return "";
        return text.length() <= maxLen ? text : (text.substring(0, maxLen) + "\n...(dipersingkat)");
    }

    private void setBadge(String text) {
        if (mUiCallback != null) mUiCallback.onStatusBadgeUpdate(text);
    }

    public void destroy() {
        mMissionActive = false;
        mBgExecutor.shutdownNow();
    }
}
