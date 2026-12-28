package com.termux.app.aistudio;

import android.app.Activity;
import android.app.AlertDialog;
import android.speech.RecognizerIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.PopupMenu;
import com.termux.shared.termux.TermuxConstants;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import com.termux.R;
import com.termux.app.TermuxActivity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Controller utama (Facade) Termux AI Studio (v3 Audited).
 */
public class AiStudioController implements MissionOrchestrator.UiCallback {

    private final TermuxActivity mActivity;
    private final RoleRouterEngine mRouter;
    private final TermuxContextScanner mContextScanner;
    private final UnifiedChatViewManager mChatView;
    private final QuickTriggerBarManager mTriggerBar;
    private final MissionOrchestrator mOrchestrator;
    private final AiTerminalBridge mBridge;
    private final AiTabPoolManager mTabPool;
    private final AiVoiceEngine mVoiceEngine;

    private LinearLayout mSplitContainer;
    private LinearLayout mTopPanel;
    private LinearLayout mNavBar;
    private LinearLayout mLandModeBar;
    private LinearLayout mTerminalPane;
    private View mSplitDivider;
    private View mSplitHandle;
    private Button mBtnToggleExtraKeys;
    private float mCustomPortraitAiWeight = -1f;
    private float mCustomLandTermWeight = -1f;
    private long mLastDividerTapMs = 0L;
    private FrameLayout mTerminalContainer;
    private Button mBtnModels;
    private boolean mIsLandscape = false;
    private boolean mLandModesExpanded = false;
    private FrameLayout mWorkspaceStack;
    private ScrollView mChatScroll;
    private LinearLayout mWebTabStrip;
    private EditText mBossInput;
    private TextView mStatusBadge;

    private Button mBtnViewChat;
    private Button mBtnViewWeb;
    private Button mBtnModeSidang;
    private Button mBtnCollapse;

    private final Map<String, Button> mWebTabButtons = new HashMap<>();
    private boolean mShowingWeb = false;
    private static final int REQ_VOICE_COMMAND = 9412;
    private static final int REQ_IMPORT_FILE = 9413;
    private static final int REQ_INSTALL_APK = 9414;
    private static final String VAULT_PREFS = "aistudio_cmd_vault";
    private static final String KEY_VAULT_JSON = "saved_commands_json";
    private boolean mIsCollapsed = false;
    private int mSplitPreset = 0; // 0=45/55, 1=70/30 (Fokus AI), 2=25/75 (Fokus Terminal)

    public AiStudioController(TermuxActivity activity) {
        this.mActivity = activity;
        this.mRouter = new RoleRouterEngine(activity);
        this.mContextScanner = new TermuxContextScanner(activity);

        ScrollView chatScroll = activity.findViewById(R.id.aistudio_chat_scroll);
        LinearLayout chatContainer = activity.findViewById(R.id.aistudio_chat_container);
        LinearLayout triggerContainer = activity.findViewById(R.id.aistudio_trigger_container);
        FrameLayout webViewContainer = activity.findViewById(R.id.aistudio_webview_container);

        this.mVoiceEngine = new AiVoiceEngine(activity);
        this.mChatView = new UnifiedChatViewManager(activity, chatScroll, chatContainer);
        this.mChatView.setVoiceEngine(mVoiceEngine);
        this.mTriggerBar = new QuickTriggerBarManager(activity, triggerContainer);
        this.mOrchestrator = new MissionOrchestrator(activity, mRouter, mContextScanner, mChatView, this);
        this.mBridge = new AiTerminalBridge(activity, mOrchestrator);
        this.mTabPool = new AiTabPoolManager(activity, webViewContainer, mBridge);
        this.mTabPool.setStatusListener((tabKey, badge, message, isError) -> {
            if (badge != null && !badge.isEmpty()) onStatusBadgeUpdate(badge);
            if (isError) {
                mChatView.addErrorMessage("TAB " + AiTabPoolManager.getDisplayName(tabKey).toUpperCase(), message);
            } else {
                mChatView.addSystemMessage(message);
            }
        });
        this.mBridge.setOriginValidator(mTabPool::isActiveUrlTrustedForBridge);
        this.mOrchestrator.attachEngines(mTabPool, mBridge);

        bindViews();
        updateSidangButtonVisual();
        setWebViewMode(false);
    }

    public boolean isShowingWebView() {
        return mShowingWeb && (mIsLandscape || !mIsCollapsed);
    }

    public void onBootstrapReady() {
        mTriggerBar.ensureFileObservers();
        mTriggerBar.refreshTriggers();
        mContextScanner.invalidatePackageCache();
        ensureBundledTool("projshare.py", "projshare");
        ensureBundledTool("pkg-guard", "pkg-guard");
        ensureCleanBashPrompt();
        fixInitPropertiesAndSyncOtaAsync();
        startLocalStockBridge();
        String startModel = mRouter.isSidangModeEnabled() ? mRouter.getPlannerModel() : mRouter.getExecutorModel();
        String startTab = mRouter.resolveTabForModel(startModel);
        mTabPool.prewarmTab(startTab);
        mChatView.addSystemMessage("Auto-start AI: Menyiapkan tab " + AiTabPoolManager.getDisplayName(startTab) + " di latar belakang...");
    }

    private void fixInitPropertiesAndSyncOtaAsync() {
        Thread t = new Thread(() -> {
            try {
                java.io.File initProp = new java.io.File(TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/etc/profile.d/init-termux-properties.sh");
                if (initProp.exists() && initProp.canWrite()) {
                    StringBuilder sb = new StringBuilder();
                    try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(initProp))) {
                        String ln;
                        while ((ln = br.readLine()) != null) sb.append(ln).append('\n');
                    }
                    String raw = sb.toString();
                    if (raw.contains("/data/data/com.termux/files/")) {
                        String fixed = raw
                            .replace("/data/data/com.termux/files/home", "$HOME")
                            .replace("/data/data/com.termux/files/usr", "$PREFIX");
                        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(initProp)) {
                            fos.write(fixed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        }
                    }
                }
                java.io.File binDir = new java.io.File(TermuxConstants.TERMUX_HOME_DIR_PATH + "/.local/bin");
                if (!binDir.exists()) binDir.mkdirs();
                String base = "https://raw.githubusercontent.com/zhakejs/termux-app/master/ota/";
                downloadOtaFile(base + "motd.txt", new java.io.File(TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/etc/motd"), false);
                downloadOtaFile(base + "ai-hub.sh", new java.io.File(binDir, "ai-hub"), true);
                downloadOtaFile(base + "pc-emu.sh", new java.io.File(binDir, "pc-emu"), true);
                downloadOtaFile(base + "tvm.sh", new java.io.File(binDir, "tvm"), true);
                downloadOtaFile(base + "vm.sh", new java.io.File(binDir, "vm"), true);
                downloadOtaFile(base + "phone-server.sh", new java.io.File(binDir, "phone-server"), true);
                downloadOtaFile(base + "ota-sync.sh", new java.io.File(binDir, "ota-sync"), true);
                if ("/data/data/com.termux.aistudio/files/usr".equals(TermuxConstants.TERMUX_PREFIX_DIR_PATH)) {
                    downloadOtaFile(base + "pkg-wrapper.sh", new java.io.File(binDir, "pkg"), true);
                }
            } catch (Exception ignored) {}
        }, "aistudio-ota-sync");
        t.setDaemon(true);
        t.start();
    }

    private void downloadOtaFile(String urlStr, java.io.File dest, boolean executable) {
        java.io.File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        java.io.File tmp = new java.io.File(parent, dest.getName() + ".tmp");
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection) new java.net.URL(urlStr + "?t=" + System.currentTimeMillis()).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(8000);
            conn.setUseCaches(false);
            if (conn.getResponseCode() != 200) return;
            try (java.io.InputStream is = conn.getInputStream(); java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp)) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
            }
            if (tmp.length() > 0) {
                if (executable) {
                    byte[] hdr = new byte[2];
                    try (java.io.FileInputStream fis = new java.io.FileInputStream(tmp)) {
                        if (fis.read(hdr) != 2 || hdr[0] != '#' || hdr[1] != '!') { tmp.delete(); return; }
                    }
                    tmp.setExecutable(true, false);
                }
                if (!tmp.renameTo(dest)) tmp.delete();
            } else {
                tmp.delete();
            }
        } catch (Exception ignored) {
            if (tmp.exists()) tmp.delete();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void bindViews() {
        mSplitContainer = mActivity.findViewById(R.id.aistudio_split_container);
        mTopPanel = mActivity.findViewById(R.id.aistudio_top_panel);
        mNavBar = mActivity.findViewById(R.id.aistudio_nav_bar);
        mLandModeBar = mActivity.findViewById(R.id.aistudio_land_mode_bar);
        mTerminalPane = mActivity.findViewById(R.id.aistudio_terminal_pane);
        mSplitDivider = mActivity.findViewById(R.id.aistudio_split_divider);
        mSplitHandle = mActivity.findViewById(R.id.aistudio_split_handle);
        mBtnToggleExtraKeys = mActivity.findViewById(R.id.aistudio_btn_toggle_extrakeys);
        mTerminalContainer = mActivity.findViewById(R.id.aistudio_terminal_container);
        SharedPreferences splitPrefs = mActivity.getSharedPreferences("aistudio_prefs", Context.MODE_PRIVATE);
        mCustomPortraitAiWeight = splitPrefs.getFloat("split_portrait_ai", -1f);
        mCustomLandTermWeight = splitPrefs.getFloat("split_land_term", -1f);
        setupDraggableSplitDivider();
        if (mBtnToggleExtraKeys != null) {
            mBtnToggleExtraKeys.setOnClickListener(v -> {
                mActivity.toggleTerminalToolbar();
                updateExtraKeysToggleVisual();
            });
            updateExtraKeysToggleVisual();
        }
        mWorkspaceStack = mActivity.findViewById(R.id.aistudio_workspace_stack);
        mChatScroll = mActivity.findViewById(R.id.aistudio_chat_scroll);
        mWebTabStrip = mActivity.findViewById(R.id.aistudio_web_tab_strip);
        mBossInput = mActivity.findViewById(R.id.aistudio_boss_input);
        mStatusBadge = mActivity.findViewById(R.id.aistudio_status_badge);

        mBtnViewChat = mActivity.findViewById(R.id.aistudio_btn_view_chat);
        mBtnViewWeb = mActivity.findViewById(R.id.aistudio_btn_view_web);
        mBtnModeSidang = mActivity.findViewById(R.id.aistudio_btn_mode_sidang);
        mBtnCollapse = mActivity.findViewById(R.id.aistudio_btn_collapse);

        if (mBtnViewChat != null) mBtnViewChat.setOnClickListener(v -> setWebViewMode(false));
        if (mBtnViewWeb != null) mBtnViewWeb.setOnClickListener(v -> {
            if (mIsCollapsed) toggleCollapseTopPanel();
            setWebViewMode(true);
            mTabPool.wakeAndRun(mTabPool.getActiveTab(), false, null);
        });

        if (mBtnModeSidang != null) {
            mBtnModeSidang.setOnClickListener(v -> {
                boolean on = mRouter.toggleSidangMode();
                updateSidangButtonVisual();
                mActivity.showToast(on ? "Mode Sidang AI: AKTIF (saling koreksi gantian)"
                    : "Mode Cepat: AKTIF (langsung estafet Gemini)", false);
            });
        }

        mBtnModels = mActivity.findViewById(R.id.aistudio_btn_models);
        if (mBtnModels != null) mBtnModels.setOnClickListener(v -> showModelAndSidangDialog());

        Button btnDrawer = mActivity.findViewById(R.id.aistudio_btn_drawer);
        if (btnDrawer != null) {
            btnDrawer.setOnClickListener(v -> {
                if (mActivity.getDrawer() != null) {
                    mActivity.getDrawer().openDrawer(Gravity.START);
                }
            });
        }

        Button btnMenu = mActivity.findViewById(R.id.aistudio_btn_menu);
        if (btnMenu != null) {
            btnMenu.setOnClickListener(v -> showToolsMenu(v));
        }

        if (mBtnCollapse != null) {
            mBtnCollapse.setOnClickListener(v -> toggleCollapseTopPanel());
            mBtnCollapse.setOnLongClickListener(v -> {
                cycleSplitPreset();
                return true;
            });
        }

        registerWebTabButton(AiTabPoolManager.TAB_GEMINI, R.id.tab_gemini);
        registerWebTabButton(AiTabPoolManager.TAB_DEEPSEEK, R.id.tab_deepseek);
        registerWebTabButton(AiTabPoolManager.TAB_CLAUDE, R.id.tab_claude);
        registerWebTabButton(AiTabPoolManager.TAB_CHATGPT, R.id.tab_chatgpt);

        Button btnScan = mActivity.findViewById(R.id.btn_scan_models);
        if (btnScan != null) {
            btnScan.setOnClickListener(v -> {
                mTabPool.scanModelsInActiveTab();
                mActivity.showToast("Memindai model aktif di akun...", false);
            });
        }

        Button btnVoiceIn = mActivity.findViewById(R.id.aistudio_btn_voice_in);
        if (btnVoiceIn != null) btnVoiceIn.setOnClickListener(v -> startVoiceCommand());

        Button btnStart = mActivity.findViewById(R.id.aistudio_btn_start);
        if (btnStart != null) {
            btnStart.setOnClickListener(v -> submitBossInput());
            btnStart.setOnLongClickListener(v -> {
                showBossPresetsDialog();
                return true;
            });
        }

        Button btnStop = mActivity.findViewById(R.id.aistudio_btn_stop);
        if (btnStop != null) btnStop.setOnClickListener(v -> {
            mVoiceEngine.stop();
            mOrchestrator.stopEverything();
        });

        if (mBossInput != null) {
            mBossInput.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitBossInput();
                    return true;
                }
                return false;
            });
        }

        Button btnAddTrigger = mActivity.findViewById(R.id.aistudio_btn_add_trigger);
        if (btnAddTrigger != null) {
            btnAddTrigger.setOnClickListener(v -> mTriggerBar.showAddTriggerDialog());
        }
    }

    private void registerWebTabButton(final String tabKey, int resId) {
        Button b = mActivity.findViewById(resId);
        if (b == null) return;
        mWebTabButtons.put(tabKey, b);
        b.setOnClickListener(v -> {
            mTabPool.wakeAndRun(tabKey, false, null);
            updateWebTabHighlight(tabKey);
        });
    }

    private void startVoiceCommand() {
        mVoiceEngine.stop();
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID");
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Ucapkan Perintah Boss...");
        try {
            mActivity.startActivityForResult(intent, REQ_VOICE_COMMAND);
        } catch (Exception e) {
            mActivity.showToast("Input suara tidak tersedia di perangkat ini.", true);
        }
    }

    public void handleIncomingIntent(Intent intent) {
        AiFileInboxHelper.handleIncomingIntent(mActivity, intent, createInboxCallback());
    }

    private void openFileImportPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            mActivity.startActivityForResult(intent, REQ_IMPORT_FILE);
        } catch (Exception e) {
            mActivity.showToast("Pemilih file tidak tersedia di perangkat ini.", true);
        }
    }

    private AiFileInboxHelper.Callback createInboxCallback() {
        return new AiFileInboxHelper.Callback() {
            @Override
            public void runInTerminal(String command) {
                AiStudioController.this.runInTerminal(command);
            }

            @Override
            public void sendToAi(String prompt) {
                if (mIsCollapsed) toggleCollapseTopPanel();
                setWebViewMode(false);
                mOrchestrator.startBossMission(prompt);
            }

            @Override
            public void fillBossInput(String text) {
                if (mIsCollapsed) toggleCollapseTopPanel();
                setWebViewMode(false);
                if (mBossInput != null) {
                    mBossInput.setText(text);
                    mBossInput.setSelection(text.length());
                    mBossInput.requestFocus();
                }
            }
        };
    }

    public boolean handleActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_VOICE_COMMAND) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                if (results != null && !results.isEmpty()) {
                    String spoken = results.get(0);
                    if (spoken != null && !spoken.trim().isEmpty()) {
                        if (mBossInput != null) mBossInput.setText(spoken.trim());
                        submitBossInput();
                    }
                }
            }
            return true;
        }
        if (requestCode == REQ_IMPORT_FILE) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                AiFileInboxHelper.importUri(mActivity, data.getData(), createInboxCallback());
            }
            return true;
        }
        if (requestCode == REQ_INSTALL_APK) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                AiApkInstaller.installFromUri(mActivity, data.getData());
            }
            return true;
        }
        return false;
    }

    private void submitBossInput() {
        if (mBossInput == null) return;
        String text = mBossInput.getText().toString().trim();
        if (text.isEmpty()) {
            mActivity.showToast("Tulis Perintah Boss terlebih dahulu.", false);
            return;
        }
        mBossInput.setText("");
        if (mIsCollapsed) toggleCollapseTopPanel();
        setWebViewMode(false);
        mOrchestrator.startBossMission(text);
    }

    private void setWebViewMode(boolean showWeb) {
        mShowingWeb = showWeb;
        if (mChatScroll != null) {
            mChatScroll.setVisibility(showWeb ? View.GONE : View.VISIBLE);
        }
        if (mWebTabStrip != null) {
            mWebTabStrip.setVisibility((showWeb && !mIsCollapsed) ? View.VISIBLE : View.GONE);
        }
        if (mBtnViewChat != null) {
            mBtnViewChat.setTextColor(Color.parseColor(showWeb ? "#9AA5B1" : "#4FD1C5"));
        }
        if (mBtnViewWeb != null) {
            mBtnViewWeb.setTextColor(Color.parseColor(showWeb ? "#4FD1C5" : "#9AA5B1"));
        }

        applySplitWeights();

        if (showWeb) {
            if (mActivity.getTerminalView() != null) {
                mActivity.getTerminalView().clearFocus();
            }
            updateWebTabHighlight(mTabPool.getActiveTab());
        }
    }

    private void updateExtraKeysToggleVisual() {
        if (mBtnToggleExtraKeys == null) return;
        View tb = mActivity.getTerminalToolbarViewPager();
        boolean shown = (tb != null && tb.getVisibility() == View.VISIBLE);
        mBtnToggleExtraKeys.setText(shown ? "⌨▼" : "⌨▲");
        mBtnToggleExtraKeys.setTextColor(Color.parseColor(shown ? "#90CDF4" : "#F6AD55"));
    }

    private void setupDraggableSplitDivider() {
        if (mSplitDivider == null) return;
        mSplitDivider.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY;
            private boolean moved;
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (mSplitContainer == null) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        moved = false;
                        if (mSplitHandle != null) mSplitHandle.setAlpha(1.0f);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(event.getRawX() - downX) > dp(4) || Math.abs(event.getRawY() - downY) > dp(4)) {
                            moved = true;
                        }
                        int[] loc = new int[2];
                        mSplitContainer.getLocationOnScreen(loc);
                        boolean land = isLandscapeNow();
                        if (land) {
                            int totalW = mSplitContainer.getWidth();
                            if (totalW > dp(60)) {
                                float pct = ((event.getRawX() - loc[0]) / (float) totalW) * 100f;
                                mCustomLandTermWeight = Math.max(15f, Math.min(85f, pct));
                                applySplitWeights();
                            }
                        } else {
                            int totalH = mSplitContainer.getHeight();
                            if (totalH > dp(60)) {
                                if (mIsCollapsed) mIsCollapsed = false;
                                float pct = ((event.getRawY() - loc[1]) / (float) totalH) * 100f;
                                mCustomPortraitAiWeight = Math.max(15f, Math.min(85f, pct));
                                applySplitWeights();
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (mSplitHandle != null) mSplitHandle.setAlpha(0.65f);
                        SharedPreferences.Editor ed = mActivity.getSharedPreferences("aistudio_prefs", Context.MODE_PRIVATE).edit();
                        if (!moved) {
                            long now = System.currentTimeMillis();
                            if (now - mLastDividerTapMs < 350L) {
                                if (isLandscapeNow()) {
                                    mCustomLandTermWeight = -1f;
                                    ed.remove("split_land_term").apply();
                                } else {
                                    mCustomPortraitAiWeight = -1f;
                                    ed.remove("split_portrait_ai").apply();
                                }
                                applySplitWeights();
                                mActivity.showToast("Ukuran layar di-reset ke default", false);
                                mLastDividerTapMs = 0L;
                            } else {
                                mLastDividerTapMs = now;
                            }
                        } else {
                            if (isLandscapeNow()) {
                                ed.putFloat("split_land_term", mCustomLandTermWeight).apply();
                            } else {
                                ed.putFloat("split_portrait_ai", mCustomPortraitAiWeight).apply();
                            }
                        }
                        return true;
                }
                return false;
            }
        });
    }

    public void onConfigurationChanged(Configuration newConfig) {
        applySplitWeights();
    }

    private boolean isLandscapeNow() {
        return mActivity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private void moveButtonToParent(Button btn, LinearLayout target, int insertIdx, float weight) {
        if (btn == null || target == null) return;
        if (btn.getParent() == target) return;
        if (btn.getParent() instanceof ViewGroup) {
            ((ViewGroup) btn.getParent()).removeView(btn);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        if (insertIdx >= 0 && insertIdx <= target.getChildCount()) {
            target.addView(btn, insertIdx, lp);
        } else {
            target.addView(btn, lp);
        }
    }

    private void applySplitWeights() {
        if (mTopPanel == null || mTerminalPane == null || mWorkspaceStack == null) return;
        boolean land = isLandscapeNow();
        mIsLandscape = land;

        if (mSplitContainer != null) {
            int wantOrient = land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL;
            if (mSplitContainer.getOrientation() != wantOrient) {
                mSplitContainer.setOrientation(wantOrient);
            }
            View wantFirst = land ? mTerminalPane : mTopPanel;
            if (mSplitContainer.getChildCount() > 0 && mSplitContainer.getChildAt(0) != wantFirst) {
                mSplitContainer.removeAllViews();
                if (land) {
                    mSplitContainer.addView(mTerminalPane);
                    if (mSplitDivider != null) mSplitContainer.addView(mSplitDivider);
                    mSplitContainer.addView(mTopPanel);
                } else {
                    mSplitContainer.addView(mTopPanel);
                    if (mSplitDivider != null) mSplitContainer.addView(mSplitDivider);
                    mSplitContainer.addView(mTerminalPane);
                }
            }
        }

        if (mSplitDivider != null) {
            LinearLayout.LayoutParams dlp = (LinearLayout.LayoutParams) mSplitDivider.getLayoutParams();
            if (land) {
                dlp.width = dp(12);
                dlp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            } else {
                dlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                dlp.height = dp(12);
            }
            mSplitDivider.setLayoutParams(dlp);
        }
        if (mSplitHandle != null) {
            ViewGroup.LayoutParams hlp = mSplitHandle.getLayoutParams();
            if (land) {
                hlp.width = dp(3);
                hlp.height = dp(42);
            } else {
                hlp.width = dp(42);
                hlp.height = dp(3);
            }
            mSplitHandle.setLayoutParams(hlp);
        }
        updateExtraKeysToggleVisual();

        LinearLayout.LayoutParams topLp = (LinearLayout.LayoutParams) mTopPanel.getLayoutParams();
        LinearLayout.LayoutParams termLp = (LinearLayout.LayoutParams) mTerminalPane.getLayoutParams();

        if (land) {
            moveButtonToParent(mBtnModeSidang, mLandModeBar, 0, 1f);
            moveButtonToParent(mBtnModels, mLandModeBar, 1, 1f);
            mWorkspaceStack.setVisibility(View.VISIBLE);
            if (mLandModeBar != null) mLandModeBar.setVisibility(mLandModesExpanded ? View.VISIBLE : View.GONE);
            if (mWebTabStrip != null) mWebTabStrip.setVisibility((mShowingWeb && mLandModesExpanded) ? View.VISIBLE : View.GONE);
            if (mBtnCollapse != null) mBtnCollapse.setText(mLandModesExpanded ? "▲" : "▼");
            topLp.width = 0;
            topLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            termLp.width = 0;
            termLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            if (mCustomLandTermWeight >= 15f && mCustomLandTermWeight <= 85f) {
                termLp.weight = mCustomLandTermWeight;
                topLp.weight = 100f - mCustomLandTermWeight;
            } else if (mSplitPreset == 1) {
                termLp.weight = 38f;
                topLp.weight = 62f;
            } else if (mSplitPreset == 2) {
                termLp.weight = 65f;
                topLp.weight = 35f;
            } else if (mShowingWeb) {
                termLp.weight = 45f;
                topLp.weight = 55f;
            } else {
                termLp.weight = 52f;
                topLp.weight = 48f;
            }
        } else {
            moveButtonToParent(mBtnModeSidang, mNavBar, 3, 1f);
            moveButtonToParent(mBtnModels, mNavBar, 4, 0.9f);
            if (mLandModeBar != null) mLandModeBar.setVisibility(View.GONE);
            topLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            termLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            if (mIsCollapsed) {
                mWorkspaceStack.setVisibility(View.GONE);
                if (mWebTabStrip != null) mWebTabStrip.setVisibility(View.GONE);
                topLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                topLp.weight = 0f;
                termLp.height = 0;
                termLp.weight = 100f;
                if (mBtnCollapse != null) mBtnCollapse.setText("▼");
            } else {
                mWorkspaceStack.setVisibility(View.VISIBLE);
                if (mWebTabStrip != null) mWebTabStrip.setVisibility(mShowingWeb ? View.VISIBLE : View.GONE);
                topLp.height = 0;
                termLp.height = 0;
                if (mCustomPortraitAiWeight >= 15f && mCustomPortraitAiWeight <= 85f) {
                    topLp.weight = mCustomPortraitAiWeight;
                    termLp.weight = 100f - mCustomPortraitAiWeight;
                } else if (mShowingWeb) {
                    topLp.weight = 80f;
                    termLp.weight = 20f;
                } else if (mSplitPreset == 1) {
                    topLp.weight = 70f;
                    termLp.weight = 30f;
                } else if (mSplitPreset == 2) {
                    topLp.weight = 25f;
                    termLp.weight = 75f;
                } else {
                    topLp.weight = 45f;
                    termLp.weight = 55f;
                }
                if (mBtnCollapse != null) mBtnCollapse.setText("▲");
            }
        }
        mTopPanel.setLayoutParams(topLp);
        mTerminalPane.setLayoutParams(termLp);
    }

    private void updateWebTabHighlight(String activeTab) {
        for (Map.Entry<String, Button> entry : mWebTabButtons.entrySet()) {
            boolean active = entry.getKey().equals(activeTab);
            entry.getValue().setTextColor(Color.parseColor(active ? "#4FD1C5" : "#8B949E"));
        }
    }

    private void updateSidangButtonVisual() {
        if (mBtnModeSidang == null) return;
        boolean on = mRouter.isSidangModeEnabled();
        mBtnModeSidang.setText(on ? "Sidang: ON" : "Mode Cepat");
        mBtnModeSidang.setTextColor(Color.parseColor(on ? "#F6AD55" : "#9AE6B4"));
    }

    private void toggleCollapseTopPanel() {
        if (mTopPanel == null || mTerminalPane == null || mWorkspaceStack == null) return;
        if (isLandscapeNow()) {
            mLandModesExpanded = !mLandModesExpanded;
        } else {
            mIsCollapsed = !mIsCollapsed;
        }
        applySplitWeights();
    }

    private void showModelAndSidangDialog() {
        LinearLayout box = new LinearLayout(mActivity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(10), dp(16), dp(10));

        List<String> models = mRouter.getAvailableAllModels();
        ArrayAdapter<String> adapter = new ArrayAdapter<>(mActivity, android.R.layout.simple_spinner_dropdown_item, models);

        TextView lblPlan = new TextView(mActivity);
        lblPlan.setText("Model Perencana (Fase 1):");
        box.addView(lblPlan);

        final Spinner spinPlan = new Spinner(mActivity);
        spinPlan.setAdapter(adapter);
        int idxPlan = models.indexOf(mRouter.getPlannerModel());
        if (idxPlan >= 0) spinPlan.setSelection(idxPlan);
        box.addView(spinPlan);

        TextView lblExec = new TextView(mActivity);
        lblExec.setText("Model Eksekutor (Fase 2):");
        lblExec.setPadding(0, dp(8), 0, 0);
        box.addView(lblExec);

        final Spinner spinExec = new Spinner(mActivity);
        spinExec.setAdapter(adapter);
        int idxExec = models.indexOf(mRouter.getExecutorModel());
        if (idxExec >= 0) spinExec.setSelection(idxExec);
        box.addView(spinExec);

        TextView lblAudit = new TextView(mActivity);
        lblAudit.setText("AI Pengaudit Mode Sidang (maks. 2 AI biar cepat & minim bug):");
        lblAudit.setPadding(0, dp(10), 0, dp(4));
        box.addView(lblAudit);

        final CheckBox cbGemini = new CheckBox(mActivity);
        cbGemini.setText("Gemini");
        cbGemini.setChecked(mRouter.isAuditorEnabled(AiTabPoolManager.TAB_GEMINI));
        box.addView(cbGemini);

        final CheckBox cbDeepSeek = new CheckBox(mActivity);
        cbDeepSeek.setText("DeepSeek (Aktifkan DeepThink R1)");
        cbDeepSeek.setChecked(mRouter.isAuditorEnabled(AiTabPoolManager.TAB_DEEPSEEK));
        box.addView(cbDeepSeek);

        final CheckBox cbClaude = new CheckBox(mActivity);
        cbClaude.setText("Claude");
        cbClaude.setChecked(mRouter.isAuditorEnabled(AiTabPoolManager.TAB_CLAUDE));
        box.addView(cbClaude);

        final CheckBox cbChatGpt = new CheckBox(mActivity);
        cbChatGpt.setText("ChatGPT");
        cbChatGpt.setChecked(mRouter.isAuditorEnabled(AiTabPoolManager.TAB_CHATGPT));
        box.addView(cbChatGpt);

        new AlertDialog.Builder(mActivity)
            .setTitle("Pengaturan Model & Sidang AI")
            .setView(box)
            .setPositiveButton("Simpan", (d, w) -> {
                Object p = spinPlan.getSelectedItem();
                Object e = spinExec.getSelectedItem();
                if (p != null) mRouter.setPlannerModel(p.toString());
                if (e != null) mRouter.setExecutorModel(e.toString());
                boolean gOn = cbGemini.isChecked();
                boolean cOn = cbClaude.isChecked();
                boolean dOn = cbDeepSeek.isChecked();
                boolean xOn = cbChatGpt.isChecked();
                int cnt = (gOn ? 1 : 0) + (cOn ? 1 : 0) + (dOn ? 1 : 0) + (xOn ? 1 : 0);
                boolean trimmed = false;
                if (cnt > RoleRouterEngine.MAX_AUDITORS) {
                    trimmed = true;
                    int kept = 0;
                    if (gOn) kept++;
                    if (cOn) { if (kept < RoleRouterEngine.MAX_AUDITORS) kept++; else cOn = false; }
                    if (dOn) { if (kept < RoleRouterEngine.MAX_AUDITORS) kept++; else dOn = false; }
                    if (xOn) { if (kept < RoleRouterEngine.MAX_AUDITORS) kept++; else xOn = false; }
                }
                mRouter.setAuditorEnabled(AiTabPoolManager.TAB_GEMINI, gOn);
                mRouter.setAuditorEnabled(AiTabPoolManager.TAB_CLAUDE, cOn);
                mRouter.setAuditorEnabled(AiTabPoolManager.TAB_DEEPSEEK, dOn);
                mRouter.setDeepSeekR1Enabled(dOn);
                mRouter.setAuditorEnabled(AiTabPoolManager.TAB_CHATGPT, xOn);
                mActivity.showToast(trimmed
                    ? "Disimpan (dibatasi maks. 2 AI pengaudit agar cepat & minim bug)."
                    : "Konfigurasi model & sidang disimpan.", false);
            })
            .setNeutralButton("Scan Akun", (d, w) -> {
                if (mIsCollapsed) toggleCollapseTopPanel();
                setWebViewMode(true);
                mTabPool.wakeAndRun(AiTabPoolManager.TAB_GEMINI, false, wv ->
                    wv.evaluateJavascript(AiDomScriptRegistry.getModelScannerJs(AiTabPoolManager.TAB_GEMINI), null)
                );
            })
            .setNegativeButton("Batal", null)
            .show();
    }

    private void inspectOpenedAppAndAutoFix() {
        if (!AiAppInspector.hasUsageStatsPermission(mActivity)) {
            mActivity.showToast("Aktifkan izin 'Akses Penggunaan' untuk Termux AI Studio dulu.", true);
            try {
                mActivity.startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            } catch (Exception ignored) {}
            return;
        }

        mActivity.showToast("Memindai APK terakhir yang dibuka & log error...", false);
        new Thread(() -> {
            final AiAppInspector.Snapshot snap = AiAppInspector.captureLastOpenedApp(mActivity);
            mActivity.runOnUiThread(() -> {
                if (!mActivity.isFinishing()) showInspectAutoFixDialog(snap);
            });
        }).start();
    }

    private void showInspectAutoFixDialog(final AiAppInspector.Snapshot snap) {
        LinearLayout box = new LinearLayout(mActivity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(8));

        TextView info = new TextView(mActivity);
        String pkgInfo = (snap.packageName == null || snap.packageName.isEmpty())
            ? "Belum ada APK lain terdeteksi dalam 5 menit terakhir."
            : "APK: " + snap.appLabel + "\nPaket: " + snap.packageName;
        String logInfo = snap.hasLogAccess
            ? "Logcat error: Tertangkap otomatis."
            : "Logcat sistem: Belum diizinkan (opsional via Shizuku: pm grant com.termux.aistudio android.permission.READ_LOGS)";
        info.setText(pkgInfo + "\n" + logInfo);
        box.addView(info);

        final EditText noteIn = new EditText(mActivity);
        noteIn.setHint("Keluhan/instruksi (misal: tombol crash, benerin skrip)");
        box.addView(noteIn);

        final CheckBox cbPush = new CheckBox(mActivity);
        cbPush.setText("Otomatis commit & git push ke GitHub setelah fix");
        cbPush.setChecked(true);
        box.addView(cbPush);

        new AlertDialog.Builder(mActivity)
            .setTitle("Inspeksi APK -> Auto-Fix & GitHub")
            .setView(box)
            .setPositiveButton("Analisa & Fix", (d, w) -> {
                if (mIsCollapsed) toggleCollapseTopPanel();
                setWebViewMode(false);
                String note = noteIn.getText().toString().trim();
                StringBuilder prompt = new StringBuilder();
                prompt.append("Saya baru saja membuka APK: ")
                    .append(snap.appLabel)
                    .append(" (").append(snap.packageName).append(").\n");
                if (!note.isEmpty()) {
                    prompt.append("Masalah yang terlihat: ").append(note).append("\n");
                }
                if (snap.hasLogAccess) {
                    prompt.append("\nLOG ERROR ANDROID (logcat):\n```\n")
                        .append(snap.errorLog).append("\n```\n");
                }
                prompt.append("\nTugas: Cek proyek/skrip terkait di Termux, analisa penyebab bug, perbaiki skrip/kodenya secara aman");
                if (cbPush.isChecked()) {
                    prompt.append(", lalu jalankan git status, commit dengan pesan jelas, dan git push ke GitHub.");
                } else {
                    prompt.append(" (jangan git push dulu, tampilkan diff saja).");
                }
                mOrchestrator.startBossMission(prompt.toString());
            })
            .setNegativeButton("Batal", null)
            .show();
    }

    private void toggleFloatingButton() {
        Intent svc = new Intent(mActivity, AiStudioFloatingButtonService.class);
        if (AiStudioFloatingButtonService.isRunning()) {
            mActivity.stopService(svc);
            mActivity.showToast("Tombol melayang dimatikan.", false);
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(mActivity)) {
            mActivity.showToast("Aktifkan izin 'Tampilkan di atas aplikasi lain' dulu.", true);
            try {
                Intent perm = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + mActivity.getPackageName()));
                mActivity.startActivity(perm);
            } catch (Exception ignored) {}
            return;
        }
        try {
            mActivity.startService(svc);
            mActivity.showToast("Tombol melayang (>_) aktif. Tahan lama bubble untuk menutup.", false);
        } catch (Exception e) {
            mActivity.showToast("Gagal menyalakan tombol melayang: " + e.getMessage(), true);
        }
    }

    private void cycleSplitPreset() {
        mIsCollapsed = false;
        mSplitPreset = (mSplitPreset + 1) % 3;
        applySplitWeights();
        String label = mSplitPreset == 1 ? "Fokus AI (70/30)"
            : (mSplitPreset == 2 ? "Fokus Terminal (25/75)" : "Seimbang (45/55)");
        mActivity.showToast("Rasio Layar: " + label, false);
    }

    private File ensureBundledTool(String assetName, String targetName) {
        try {
            File binDir = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".local/bin");
            if (!binDir.exists()) binDir.mkdirs();
            File out = new File(binDir, targetName);
            try (InputStream in = mActivity.getAssets().open(assetName);
                 FileOutputStream fos = new FileOutputStream(out)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
            }
            out.setExecutable(true, false);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private void runInTerminal(String cmd) {
        TerminalSession s = mActivity.getCurrentSession();
        if (s == null || !s.isRunning() || s.getPid() <= 0) {
            mActivity.showToast("Sesi terminal belum aktif.", false);
            return;
        }
        TerminalEmulator emu = s.getEmulator();
        if (emu != null && emu.isAlternateBufferActive()) {
            mActivity.showToast("Keluar dari editor/layar penuh (nano/vim) dulu.", true);
            return;
        }
        s.write(cmd + "\n");
    }

    private void copyTerminalLogToClipboard() {
        String tail = mContextScanner.readTerminalTail(30);
        if (tail == null || tail.trim().isEmpty()) {
            mActivity.showToast("Layar terminal masih kosong.", false);
            return;
        }
        ClipboardManager cm = (ClipboardManager) mActivity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Termux Log", tail));
            mActivity.showToast("30 baris log terminal disalin ke clipboard.", false);
        }
    }

    private void analyzeTerminalErrorWithAi() {
        String tail = mContextScanner.readTerminalTail(25);
        if (tail == null || tail.trim().isEmpty()) {
            mActivity.showToast("Tidak ada output terminal untuk dianalisa.", false);
            return;
        }
        if (mIsCollapsed) toggleCollapseTopPanel();
        setWebViewMode(false);
        String prompt = "Analisa error/output terminal terakhir ini dan berikan langkah atau perintah perbaikan yang paling aman:\n```\n"
            + tail + "\n```";
        mOrchestrator.startBossMission(prompt);
    }

    private void showBossPresetsDialog() {
        final String[] labels = new String[] {
            "Analisa error terminal terakhir",
            "Cek git status, diff & sarankan commit",
            "Ringkas struktur proyek & cari potensi bug",
            "Cek status build GitHub Actions terbaru",
            "Bersihkan file sementara / cache proyek"
        };
        final String[] prompts = new String[] {
            "Analisa output/error terminal terakhir dan berikan perbaikan paling aman.",
            "Jalankan git status dan git diff --stat, lalu sarankan pesan commit yang rapi.",
            "Pindai struktur folder proyek saat ini dan sebutkan potensi bug atau file yang kurang.",
            "Cek 5 run GitHub Actions terbaru memakai gh run list -L 5 dan rangkum hasilnya.",
            "Cari file sampah/cache sementara yang aman dibersihkan di proyek ini tanpa menghapus kode inti."
        };
        new AlertDialog.Builder(mActivity)
            .setTitle("Preset Perintah Boss Cepat")
            .setItems(labels, (d, which) -> {
                if (mIsCollapsed) toggleCollapseTopPanel();
                setWebViewMode(false);
                mOrchestrator.startBossMission(prompts[which]);
            })
            .setNegativeButton("Batal", null)
            .show();
    }

    private void installExtraKeysPreset() {
        try {
            File termuxDir = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".termux");
            if (!termuxDir.exists()) termuxDir.mkdirs();
            File props = new File(termuxDir, "termux.properties");
            String newLine = "extra-keys = [['ESC','DRAWER','=','-','HOME','UP','END','PGUP'],"
                + "['TAB','CTRL','ALT','/','LEFT','DOWN','RIGHT','PGDN']]";
            StringBuilder sb = new StringBuilder();
            boolean replaced = false;
            if (props.isFile()) {
                try (BufferedReader br = new BufferedReader(new FileReader(props))) {
                    String ln;
                    while ((ln = br.readLine()) != null) {
                        if (ln.trim().startsWith("extra-keys")) {
                            sb.append(newLine).append("\n");
                            replaced = true;
                        } else {
                            sb.append(ln).append("\n");
                        }
                    }
                }
            }
            if (!replaced) sb.append(newLine).append("\n");
            try (FileOutputStream fos = new FileOutputStream(props)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            runInTerminal("termux-reload-settings");
            mActivity.showToast("Tombol bawah (≡ & =) dipasang.", false);
        } catch (Exception e) {
            mActivity.showToast("Gagal pasang extra-keys: " + e.getMessage(), true);
        }
    }

    private void showToolsMenu(View anchor) {
        final String[] labels = new String[] {
            "Cloud Hub Fitur GitHub (ai-hub)",
            "Terminal VM Headless (tvm)",
            "HP Jadi Server (Lokal / Publik / SSH)",
            "PC Emulator (Desktop / Wine / QEMU)",
            "Sinkron Live OTA (Tanpa Install APK)",
            "Pasang APK / XAPK / APKS",
            "Hubungkan / Akses Termux Asli",
            "Impor File / ZIP ke Termux",
            "Lihat APK Terbuka -> Fix & Push",
            "Analisa Error Terminal (AI)",
            "Salin 30 Baris Log Terminal",
            "Preset Perintah Boss Cepat",
            "Brankas Perintah (Snippets)",
            "Bagi Proyek (Wi-Fi PIN)",
            "Terima Proyek (Wi-Fi PIN)",
            "Web Server Lokal (Port 8080)",
            "Cek Build GitHub Actions",
            "Ganti Rasio Layar (Split)",
            "Bersihkan Chat AI",
            "Jalankan Kode Clipboard",
            "Pasang / Cek pkg-guard",
            "Pasang Tombol Bawah (≡ & =)",
            AiStudioFloatingButtonService.isRunning()
                ? "Matikan Tombol Melayang (>_)" : "Aktifkan Tombol Melayang (>_)",
            mVoiceEngine.isEnabled()
                ? "Suara AI: ON (Ketuk untuk Matikan)" : "Suara AI: OFF (Ketuk untuk Nyalakan)"
        };
        final int[] ids = new int[] {
            20, 23, 21, 22, 19, 18, 17, 15, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 16
        };
        new AlertDialog.Builder(mActivity)
            .setTitle("Menu Alat Termux AI Studio")
            .setItems(labels, (dialog, which) -> {
                int id = ids[which];
                if (id == 20) {
                    runInTerminal("ai-hub");
                } else if (id == 24) {
                    runInTerminal("tvm");
                } else if (id == 23) {
                    runInTerminal("phone-server");
                } else if (id == 21) {
                    runInTerminal("pc-emu");
                } else if (id == 22) {
                    runInTerminal("ota-sync");
                } else if (id == 19) {
                    openApkInstallerPicker();
                } else if (id == 18) {
                    requestOrRunStockTermux();
                } else if (id == 17) {
                    openFileImportPicker();
                } else if (id == 15) {
                    inspectOpenedAppAndAutoFix();
                } else if (id == 1) {
                    analyzeTerminalErrorWithAi();
                } else if (id == 2) {
                    copyTerminalLogToClipboard();
                } else if (id == 3) {
                    showBossPresetsDialog();
                } else if (id == 4) {
                    showCommandVaultDialog();
                } else if (id == 5) {
                    if (ensureBundledTool("projshare.py", "projshare") != null) {
                        runInTerminal("python3 ~/.local/bin/projshare send .");
                    } else {
                        mActivity.showToast("Gagal menyiapkan projshare.", true);
                    }
                } else if (id == 6) {
                    promptReceiveProject();
                } else if (id == 7) {
                    runInTerminal("python3 -m http.server 8080 --bind 0.0.0.0");
                    mActivity.showToast("Server lokal jalan di port 8080 (Ctrl+C untuk stop).", false);
                } else if (id == 8) {
                    runInTerminal("gh run list -L 5");
                } else if (id == 9) {
                    cycleSplitPreset();
                } else if (id == 10) {
                    mChatView.clearMessages();
                } else if (id == 11) {
                    promptRunClipboardCode();
                } else if (id == 12) {
                    if (ensureBundledTool("pkg-guard", "pkg-guard") != null) {
                        runInTerminal("bash ~/.local/bin/pkg-guard install-wrappers && bash ~/.local/bin/pkg-guard status");
                    } else {
                        mActivity.showToast("Gagal menyiapkan pkg-guard.", true);
                    }
                } else if (id == 13) {
                    installExtraKeysPreset();
                } else if (id == 14) {
                    toggleFloatingButton();
                } else if (id == 16) {
                    boolean on = mVoiceEngine.toggleEnabled();
                    mActivity.showToast(on ? "Suara AI: AKTIF" : "Suara AI: MATI", false);
                    if (on) mVoiceEngine.speakAiReply("Suara Termux AI Studio aktif.");
                }
            })
            .setNegativeButton("Tutup", null)
            .show();
    }

    private void showCommandVaultDialog() {
        SharedPreferences prefs = mActivity.getSharedPreferences(VAULT_PREFS, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_VAULT_JSON, "[]");
        final List<String> names = new ArrayList<>();
        final List<String> cmds = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                names.add(o.optString("name", "Perintah"));
                cmds.add(o.optString("cmd", ""));
            }
        } catch (Exception ignored) {}

        if (names.isEmpty()) {
            names.add("Git Status & Log Ringkas");
            cmds.add("git status -sb && git log -n 5 --oneline");
            names.add("Cek IP Wi-Fi / Hotspot");
            cmds.add("ip -4 -br addr");
        }

        String[] items = new String[names.size()];
        for (int i = 0; i < names.size(); i++) {
            items[i] = names.get(i) + "\n  $ " + cmds.get(i);
        }

        new AlertDialog.Builder(mActivity)
            .setTitle("Brankas Perintah Favorit")
            .setItems(items, (d, which) -> runInTerminal(cmds.get(which)))
            .setPositiveButton("+ Tambah", (d, w) -> showAddVaultCommandDialog(prefs, raw))
            .setNegativeButton("Tutup", null)
            .show();
    }

    private void showAddVaultCommandDialog(SharedPreferences prefs, String existingJson) {
        LinearLayout form = new LinearLayout(mActivity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(8), dp(16), dp(8));

        final EditText nameIn = new EditText(mActivity);
        nameIn.setHint("Nama perintah (misal: Push Master)");
        form.addView(nameIn);

        final EditText cmdIn = new EditText(mActivity);
        cmdIn.setHint("Isi perintah (misal: git add -A && git push)");
        form.addView(cmdIn);

        new AlertDialog.Builder(mActivity)
            .setTitle("Simpan Perintah ke Brankas")
            .setView(form)
            .setPositiveButton("Simpan", (d, w) -> {
                String n = nameIn.getText().toString().trim();
                String c = cmdIn.getText().toString().trim();
                if (n.isEmpty() || c.isEmpty()) {
                    mActivity.showToast("Nama dan perintah wajib diisi.", false);
                    return;
                }
                try {
                    JSONArray arr = new JSONArray(existingJson);
                    JSONObject obj = new JSONObject();
                    obj.put("name", n);
                    obj.put("cmd", c);
                    arr.put(obj);
                    prefs.edit().putString(KEY_VAULT_JSON, arr.toString()).apply();
                    mActivity.showToast("Disimpan ke Brankas: " + n, false);
                } catch (Exception ignored) {}
            })
            .setNegativeButton("Batal", null)
            .show();
    }

    private void promptReceiveProject() {
        LinearLayout form = new LinearLayout(mActivity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(8), dp(16), dp(8));

        final EditText pinIn = new EditText(mActivity);
        pinIn.setHint("PIN 6 digit (kosongkan = ketik di terminal)");
        form.addView(pinIn);

        final EditText ipIn = new EditText(mActivity);
        ipIn.setHint("IP:PORT pengirim (opsional, kosongkan = auto-scan)");
        form.addView(ipIn);

        new AlertDialog.Builder(mActivity)
            .setTitle("Terima Proyek via Wi-Fi")
            .setView(form)
            .setPositiveButton("Terima", (d, w) -> {
                if (ensureBundledTool("projshare.py", "projshare") == null) {
                    mActivity.showToast("Gagal menyiapkan projshare.", true);
                    return;
                }
                String pin = pinIn.getText().toString().replaceAll("[^0-9]", "");
                String ip = ipIn.getText().toString().replaceAll("[^0-9.:]", "");
                StringBuilder cmd = new StringBuilder("python3 ~/.local/bin/projshare recv");
                if (!ip.isEmpty()) cmd.append(" --ip ").append(ip);
                if (!pin.isEmpty()) cmd.append(" --pin ").append(pin);
                runInTerminal(cmd.toString());
            })
            .setNegativeButton("Batal", null)
            .show();
    }

    private void promptRunClipboardCode() {
        ClipboardManager cm = (ClipboardManager) mActivity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            mActivity.showToast("Clipboard kosong.", false);
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence cs = clip.getItemAt(0).coerceToText(mActivity);
        final String text = cs == null ? "" : cs.toString().trim();
        if (text.isEmpty()) {
            mActivity.showToast("Clipboard kosong.", false);
            return;
        }

        String preview = text.length() > 350 ? text.substring(0, 350) + "\n..." : text;
        new AlertDialog.Builder(mActivity)
            .setTitle("Jalankan Kode dari Clipboard?")
            .setMessage(preview)
            .setPositiveButton("Jalankan", (d, w) -> mOrchestrator.runExternalClipboardCode(text))
            .setNegativeButton("Batal", null)
            .show();
    }

    @Override
    public void onStatusBadgeUpdate(String badgeText) {
        if (mStatusBadge != null && badgeText != null) {
            mStatusBadge.setText(badgeText);
        }
    }

    @Override
    public void onRefreshTriggersRequested() {
        mTriggerBar.refreshTriggers();
    }

    public boolean handleBackPressed() {
        if (mShowingWeb) {
            if (mTabPool.canActiveGoBack()) return true;
            setWebViewMode(false);
            return true;
        }
        return false;
    }

    public void onResume() {
        mTabPool.onResume();
        mTriggerBar.refreshTriggers();
    }

    public void onStop() {
        mTabPool.onStop();
    }

    public void onTrimMemory(int level) {
        mTabPool.onTrimMemory();
    }

    private volatile java.net.ServerSocket mLocalStockBridgeServer;

    public void onDestroy() {
        try { if (mLocalStockBridgeServer != null) mLocalStockBridgeServer.close(); } catch (Exception ignored) {}
        mOrchestrator.destroy();
        mTriggerBar.destroy();
        mBridge.destroy();
        mVoiceEngine.destroy();
        mTabPool.onDestroy();
    }

    private void requestOrRunStockTermux() {
        final String perm = "com.termux.permission.RUN_COMMAND";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && mActivity.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            mActivity.requestPermissions(new String[]{perm}, 2049);
            mActivity.showToast("Izinkan akses Termux pada popup yang muncul.", false);
            return;
        }
        final EditText input = new EditText(mActivity);
        input.setHint("Perintah untuk Termux asli (misal: ls -la ~)");
        new AlertDialog.Builder(mActivity)
            .setTitle("Jalankan di Termux Asli (com.termux)")
            .setMessage("Izin RUN_COMMAND aktif. Pastikan allow-external-apps=true di Termux asli.")
            .setView(input)
            .setPositiveButton("Jalankan", (d, w) -> {
                String cmd = input.getText().toString().trim();
                if (cmd.isEmpty()) return;
                try {
                    Intent intent = new Intent("com.termux.RUN_COMMAND");
                    intent.setClassName("com.termux", "com.termux.app.RunCommandService");
                    intent.putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash");
                    intent.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-lc", cmd});
                    intent.putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home");
                    intent.putExtra("com.termux.RUN_COMMAND_BACKGROUND", false);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        mActivity.startForegroundService(intent);
                    } else {
                        mActivity.startService(intent);
                    }
                    mActivity.showToast("Perintah dikirim ke Termux asli.", false);
                } catch (Exception e) {
                    mActivity.showToast("Gagal kirim ke Termux asli: " + e.getMessage(), true);
                }
            })
            .setNegativeButton("Tutup", null)
            .show();
    }

    private void openApkInstallerPicker() {
        if (!AiApkInstaller.ensureInstallPermission(mActivity)) return;
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            mActivity.startActivityForResult(intent, REQ_INSTALL_APK);
        } catch (Exception e) {
            mActivity.showToast("Gagal membuka pemilih file APK/XAPK: " + e.getMessage(), true);
        }
    }

    private void ensureCleanBashPrompt() {
        try {
            File home = new File(TermuxConstants.TERMUX_HOME_DIR_PATH);
            if (!home.exists()) home.mkdirs();
            File bashrc = new File(home, ".bashrc");
            if (!bashrc.exists()) {
                String rc = "export TERM=xterm-256color\n"
                    + "export PS1='\\[\\e[0;32m\\]\\w\\[\\e[0m\\] \\$ '\n";
                try (FileOutputStream fos = new FileOutputStream(bashrc)) {
                    fos.write(rc.getBytes(StandardCharsets.UTF_8));
                }
            }
            File profile = new File(home, ".bash_profile");
            if (!profile.exists()) {
                String prof = "[ -f ~/.bashrc ] && . ~/.bashrc\n";
                try (FileOutputStream fos = new FileOutputStream(profile)) {
                    fos.write(prof.getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception ignored) {}
    }


    private void startLocalStockBridge() {
        Thread t = new Thread(() -> {
            try {
                final String token = java.util.UUID.randomUUID().toString();
                java.net.ServerSocket server = new java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"));
                mLocalStockBridgeServer = server;
                int port = server.getLocalPort();

                File home = new File(TermuxConstants.TERMUX_HOME_DIR_PATH);
                File localBin = new File(home, ".local/bin");
                if (!localBin.exists()) localBin.mkdirs();

                File cfg = new File(localBin, ".tux_bridge");
                try (FileOutputStream fos = new FileOutputStream(cfg)) {
                    fos.write((port + " " + token + "\n").getBytes(StandardCharsets.UTF_8));
                }
                cfg.setReadable(false, false);
                cfg.setReadable(true, true);

                File tuxBin = new File(localBin, "tux");
                String tuxScript = "#!/data/data/com.termux.aistudio/files/usr/bin/python3\n"
                    + "import os, socket, sys\n"
                    + "cfg = os.path.expanduser('~/.local/bin/.tux_bridge')\n"
                    + "if not os.path.exists(cfg):\n"
                    + "    print('[AI Studio] Jembatan Termux belum aktif, buka ulang aplikasi.'); sys.exit(1)\n"
                    + "port, tok = open(cfg).read().strip().split(' ', 1)\n"
                    + "cmd = ' '.join(sys.argv[1:]).strip()\n"
                    + "msg = (tok + ' OPEN' + chr(10)) if not cmd else (tok + ' RUN ' + cmd + chr(10))\n"
                    + "s = socket.create_connection(('127.0.0.1', int(port)), timeout=125)\n"
                    + "s.sendall(msg.encode('utf-8'))\n"
                    + "chunks = []\n"
                    + "while True:\n"
                    + "    d = s.recv(4096)\n"
                    + "    if not d: break\n"
                    + "    chunks.append(d)\n"
                    + "resp = b''.join(chunks).decode('utf-8', 'ignore').strip()\n"
                    + "s.close()\n"
                    + "if resp: print(resp)\n";
                try (FileOutputStream fos = new FileOutputStream(tuxBin)) {
                    fos.write(tuxScript.getBytes(StandardCharsets.UTF_8));
                }
                tuxBin.setExecutable(true, false);

                File pkgBin = new File(localBin, "pkg");
                String pkgScript = "#!/data/data/com.termux.aistudio/files/usr/bin/bash\n"
                    + "echo \"[AI Studio] Mengalihkan 'pkg $*' ke Termux standar...\"\n"
                    + "exec ~/.local/bin/tux pkg \"$@\"\n";
                try (FileOutputStream fos = new FileOutputStream(pkgBin)) {
                    fos.write(pkgScript.getBytes(StandardCharsets.UTF_8));
                }
                pkgBin.setExecutable(true, false);

                File bashrc = new File(home, ".bashrc");
                String existingRc = "";
                if (bashrc.exists()) {
                    try (BufferedReader br = new BufferedReader(new FileReader(bashrc))) {
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line).append("\n");
                        existingRc = sb.toString();
                    }
                }
                if (!existingRc.contains(".local/bin")) {
                    try (FileOutputStream fos = new FileOutputStream(bashrc, true)) {
                        fos.write("\nexport PATH=\"$HOME/.local/bin:$PATH\"\n".getBytes(StandardCharsets.UTF_8));
                    }
                }

                while (!server.isClosed()) {
                    try (java.net.Socket client = server.accept()) {
                        BufferedReader in = new BufferedReader(new java.io.InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                        String line = in.readLine();
                        if (line == null || !line.startsWith(token + " ")) continue;
                        String payload = line.substring(token.length() + 1).trim();
                        String reply;
                        if ("OPEN".equals(payload)) {
                            reply = dispatchManualStockTermux(null);
                        } else if (payload.startsWith("RUN ")) {
                            reply = dispatchManualStockTermux(payload.substring(4).trim());
                        } else {
                            reply = "[AI Studio] Perintah tidak dikenal.";
                        }
                        client.getOutputStream().write((reply + "\n").getBytes(StandardCharsets.UTF_8));
                    } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
        }, "AiStudioStockBridge");
        t.setDaemon(true);
        t.start();
    }

    private String dispatchManualStockTermux(final String cmd) {
        if (cmd == null || cmd.isEmpty()) {
            mActivity.runOnUiThread(() -> {
                try {
                    Intent open = new Intent();
                    open.setClassName("com.termux", "com.termux.app.TermuxActivity");
                    open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    mActivity.startActivity(open);
                } catch (Exception e) {
                    mActivity.showToast("Termux standar (com.termux) belum terpasang.", true);
                }
            });
            return "[AI Studio] Membuka Termux standar...";
        }
        final String perm = "com.termux.permission.RUN_COMMAND";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && mActivity.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            mActivity.runOnUiThread(() -> {
                mActivity.requestPermissions(new String[]{perm}, 2049);
                mActivity.showToast("Izinkan akses Termux pada popup, lalu ulangi perintah.", false);
            });
            return "[AI Studio] Meminta izin RUN_COMMAND — izinkan di popup lalu ulangi perintah.";
        }
        try {
            String execCmd = cmd;
            if ((execCmd.startsWith("pkg install ") || execCmd.startsWith("pkg upgrade") || execCmd.startsWith("pkg i ")) && !execCmd.contains(" -y")) {
                execCmd = execCmd.replaceFirst("^(pkg (?:install|upgrade|i))", "$1 -y");
            }
            final String finalCmd = "DEBIAN_FRONTEND=noninteractive " + execCmd;
            final Context appCtx = mActivity.getApplicationContext();
            final int reqId = (int) (System.currentTimeMillis() & 0x7FFFFFFF);
            final String action = appCtx.getPackageName() + ".ACTION_MANUAL_STOCK_RES_" + reqId;
            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            final String[] outHolder = new String[]{"[AI Studio] Timeout menunggu respons Termux standar (pastikan allow-external-apps=true)."};

            final android.content.BroadcastReceiver receiver = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    try { appCtx.unregisterReceiver(this); } catch (Exception ignored) {}
                    android.os.Bundle res = intent.getBundleExtra("result");
                    int code = res != null ? res.getInt("exitCode", -1) : -1;
                    String out = res != null ? res.getString("stdout", "") : "";
                    String err = res != null ? res.getString("stderr", "") : "";
                    String errMsg = res != null ? res.getString("errmsg", "") : "";
                    StringBuilder sb = new StringBuilder();
                    if (out != null && !out.trim().isEmpty()) sb.append(out.trim()).append("\n");
                    if (err != null && !err.trim().isEmpty()) sb.append(err.trim()).append("\n");
                    if (errMsg != null && !errMsg.trim().isEmpty()) sb.append(errMsg.trim()).append("\n");
                    if (sb.length() == 0) sb.append("[AI Studio] Selesai (exit code: ").append(code).append(")");
                    outHolder[0] = sb.toString().trim();
                    latch.countDown();
                }
            };
            android.content.IntentFilter filter = new android.content.IntentFilter(action);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                appCtx.registerReceiver(receiver, filter);
            }
            Intent cbIntent = new Intent(action);
            cbIntent.setPackage(appCtx.getPackageName());
            int flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? android.app.PendingIntent.FLAG_MUTABLE : 0);
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(appCtx, reqId, cbIntent, flags);

            Intent runIntent = new Intent("com.termux.RUN_COMMAND");
            runIntent.setClassName("com.termux", "com.termux.app.RunCommandService");
            runIntent.putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash");
            runIntent.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-lc", finalCmd});
            runIntent.putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home");
            runIntent.putExtra("com.termux.RUN_COMMAND_BACKGROUND", true);
            runIntent.putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appCtx.startForegroundService(runIntent);
            } else {
                appCtx.startService(runIntent);
            }
            if (!latch.await(120, java.util.concurrent.TimeUnit.SECONDS)) {
                try { appCtx.unregisterReceiver(receiver); } catch (Exception ignored) {}
            }
            return outHolder[0];
        } catch (Exception e) {
            return "[AI Studio] Gagal jalankan di Termux standar: " + e.getMessage();
        }
    }

    private int dp(int value) {
        float density = mActivity.getResources().getDisplayMetrics().density;
        return Math.round(value * density);
    }
}
