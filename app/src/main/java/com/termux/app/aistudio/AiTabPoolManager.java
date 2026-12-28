package com.termux.app.aistudio;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import com.termux.app.TermuxActivity;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Mengelola kolam WebView Multi-AI (Gemini, DeepSeek, Claude, ChatGPT) di balik layar:
 * - Login web resmi via Chrome Android UA spoofing + CookieManager permanen.
 * - OAuth popup real overlay (menjaga window.opener tetap utuh tanpa memory leak).
 * - Origin allowlist agar JS Bridge hanya aktif di domain AI resmi.
 * - Auto-Sleep 3-tingkat agar RAM tetap ringan.
 */
public class AiTabPoolManager {

    public static final String TAB_GEMINI = "gemini";
    public static final String TAB_DEEPSEEK = "deepseek";
    public static final String TAB_CLAUDE = "claude";
    public static final String TAB_CHATGPT = "chatgpt";

    private static final String CHROME_ANDROID_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 "
        + "(KHTML, like Gecko) Chrome/131.0.6778.200 Mobile Safari/537.36";

    private static final long DEEP_SLEEP_IDLE_MS = 90_000L;
    private static final long SWEEP_INTERVAL_MS = 35_000L;

    public interface OnPageReadyAction {
        void onReady(WebView webView);
    }

    public interface StatusListener {
        void onTabStatus(String tabKey, String badge, String message, boolean isError);
    }

    private static final long LOAD_TIMEOUT_MS = 18_000L;

    private final TermuxActivity mActivity;
    private final FrameLayout mContainer;
    private final Object mJsBridge;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private final Map<String, String> mDefaultUrls = new LinkedHashMap<>();
    private final Map<String, WebView> mWebViews = new HashMap<>();
    private final Map<String, String> mSavedUrls = new HashMap<>();
    private final Map<String, Boolean> mSleeping = new HashMap<>();
    private final Map<String, Boolean> mPageLoaded = new HashMap<>();
    private final Map<String, Long> mLastActive = new HashMap<>();
    private final Map<String, OnPageReadyAction> mPendingActions = new HashMap<>();
    private final Map<String, Runnable> mScheduledReadyRunnables = new HashMap<>();
    private final Map<String, Runnable> mTimeoutRunnables = new HashMap<>();

    private StatusListener mStatusListener;
    private String mActiveTab = TAB_GEMINI;
    private WebView mPopupWebView = null;

    private final Runnable mSleepSweeper = new Runnable() {
        @Override
        public void run() {
            putInactiveTabsToSleep(false);
            mHandler.postDelayed(this, SWEEP_INTERVAL_MS);
        }
    };

    public AiTabPoolManager(TermuxActivity activity, FrameLayout container, Object jsBridge) {
        this.mActivity = activity;
        this.mContainer = container;
        this.mJsBridge = jsBridge;

        mDefaultUrls.put(TAB_GEMINI, "https://gemini.google.com/app");
        mDefaultUrls.put(TAB_DEEPSEEK, "https://chat.deepseek.com/");
        mDefaultUrls.put(TAB_CLAUDE, "https://claude.ai/");
        mDefaultUrls.put(TAB_CHATGPT, "https://chatgpt.com/");

        CookieManager.getInstance().setAcceptCookie(true);
        mHandler.postDelayed(mSleepSweeper, SWEEP_INTERVAL_MS);
    }

    public void setStatusListener(StatusListener listener) {
        this.mStatusListener = listener;
    }

    private void emitStatus(String tabKey, String badge, String message, boolean isError) {
        if (mStatusListener != null) {
            mHandler.post(() -> mStatusListener.onTabStatus(tabKey, badge, message, isError));
        }
    }

    public boolean isTabLoaded(String tabKey) {
        return Boolean.TRUE.equals(mPageLoaded.get(tabKey)) && !Boolean.TRUE.equals(mSleeping.get(tabKey));
    }

    public void prewarmTab(final String tabKey) {
        if (!mDefaultUrls.containsKey(tabKey)) return;
        if (mWebViews.containsKey(tabKey) && !Boolean.TRUE.equals(mSleeping.get(tabKey))) return;
        wakeAndRun(tabKey, false, null);
    }

    private void scheduleLoadTimeout(final String tabKey) {
        cancelLoadTimeout(tabKey);
        Runnable t = () -> {
            mTimeoutRunnables.remove(tabKey);
            if (mPendingActions.containsKey(tabKey)) {
                mPendingActions.remove(tabKey);
                String name = getDisplayName(tabKey);
                emitStatus(tabKey, "TAB?",
                    "Tab " + name + " belum terbuka / tidak merespons (18 detik). Ketuk [Web/Login] -> " + name + " untuk membuka atau login.",
                    true);
            }
        };
        mTimeoutRunnables.put(tabKey, t);
        mHandler.postDelayed(t, LOAD_TIMEOUT_MS);
    }

    private void cancelLoadTimeout(String tabKey) {
        Runnable t = mTimeoutRunnables.remove(tabKey);
        if (t != null) mHandler.removeCallbacks(t);
    }

    public String getActiveTab() {
        return mActiveTab;
    }

    public static String getDisplayName(String tabKey) {
        if (TAB_GEMINI.equals(tabKey)) return "Gemini";
        if (TAB_DEEPSEEK.equals(tabKey)) return "DeepSeek";
        if (TAB_CLAUDE.equals(tabKey)) return "Claude";
        if (TAB_CHATGPT.equals(tabKey)) return "ChatGPT";
        return tabKey;
    }

    public static String getAccentColor(String tabKey) {
        if (TAB_GEMINI.equals(tabKey)) return "#4FD1C5";
        if (TAB_DEEPSEEK.equals(tabKey)) return "#63B3ED";
        if (TAB_CLAUDE.equals(tabKey)) return "#F6AD55";
        if (TAB_CHATGPT.equals(tabKey)) return "#68D391";
        return "#A0AEC0";
    }

    public static boolean isTrustedAiHost(String url) {
        if (url == null) return false;
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme)) return false;
        String host = uri.getHost();
        if (host == null) return false;
        String h = host.toLowerCase(Locale.US);
        return h.equals("gemini.google.com")
            || h.equals("chat.deepseek.com")
            || h.equals("claude.ai")
            || h.equals("chatgpt.com")
            || h.equals("chat.openai.com");
    }

    private static boolean isAllowedInWebView(String url) {
        if (url == null) return false;
        if ("about:blank".equals(url)) return true;
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) return false;
        String host = uri.getHost();
        if (host == null) return false;
        String h = host.toLowerCase(Locale.US);
        if (isTrustedAiHost(url)) return true;
        return h.endsWith(".google.com") || h.equals("google.com")
            || h.endsWith(".google.co.id") || h.equals("google.co.id")
            || h.endsWith(".googleapis.com") || h.endsWith(".gstatic.com") || h.endsWith(".youtube.com")
            || h.endsWith(".deepseek.com") || h.equals("deepseek.com")
            || h.endsWith(".claude.ai") || h.endsWith(".anthropic.com")
            || h.endsWith(".openai.com") || h.endsWith(".chatgpt.com") || h.endsWith(".oaistatic.com")
            || h.endsWith(".cloudflare.com") || h.endsWith(".challenges.cloudflare.com")
            || h.endsWith(".apple.com") || h.endsWith(".microsoftonline.com") || h.endsWith(".live.com")
            || h.endsWith(".github.com") || h.equals("github.com")
            || h.endsWith(".auth0.com") || h.endsWith(".hcaptcha.com") || h.endsWith(".recaptcha.net");
    }

    private static boolean isUrlMatchingTabApp(String tabKey, String url) {
        if (!isTrustedAiHost(url)) return false;
        String h = Uri.parse(url).getHost();
        if (h == null) return false;
        h = h.toLowerCase(Locale.US);
        if (TAB_GEMINI.equals(tabKey)) return h.equals("gemini.google.com");
        if (TAB_DEEPSEEK.equals(tabKey)) return h.equals("chat.deepseek.com");
        if (TAB_CLAUDE.equals(tabKey)) return h.equals("claude.ai");
        if (TAB_CHATGPT.equals(tabKey)) return h.equals("chatgpt.com") || h.equals("chat.openai.com");
        return false;
    }

    public boolean isActiveUrlTrustedForBridge() {
        WebView wv = mWebViews.get(mActiveTab);
        if (wv == null) return false;
        String url = wv.getUrl();
        if (url == null) url = mSavedUrls.get(mActiveTab);
        return isTrustedAiHost(url);
    }

    public void wakeAndRun(final String tabKey, boolean sleepOthersImmediately, final OnPageReadyAction action) {
        if (!mDefaultUrls.containsKey(tabKey)) return;

        closePopupWebView();

        String previousTab = mActiveTab;
        for (Map.Entry<String, WebView> entry : mWebViews.entrySet()) {
            String key = entry.getKey();
            if (key.equals(tabKey)) continue;
            WebView other = entry.getValue();
            if (sleepOthersImmediately) {
                deepSleepTab(key, other);
            } else {
                other.onPause();
                other.setVisibility(View.GONE);
                if (key.equals(previousTab)) {
                    mLastActive.put(key, System.currentTimeMillis());
                }
            }
        }

        mActiveTab = tabKey;
        mLastActive.put(tabKey, System.currentTimeMillis());

        WebView wv = mWebViews.get(tabKey);
        if (wv == null) {
            wv = createWebView(tabKey);
            mWebViews.put(tabKey, wv);
            mContainer.addView(wv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ));
            mPageLoaded.put(tabKey, false);
            if (action != null) {
                mPendingActions.put(tabKey, action);
                emitStatus(tabKey, "LOAD",
                    "Tab " + getDisplayName(tabKey) + " belum dibuka — memuat otomatis di latar belakang...",
                    false);
                scheduleLoadTimeout(tabKey);
            }
            wv.loadUrl(mDefaultUrls.get(tabKey));
            return;
        }

        wv.setVisibility(View.VISIBLE);
        wv.onResume();
        wv.resumeTimers();

        if (Boolean.TRUE.equals(mSleeping.get(tabKey))) {
            mSleeping.put(tabKey, false);
            mPageLoaded.put(tabKey, false);
            if (action != null) {
                mPendingActions.put(tabKey, action);
                emitStatus(tabKey, "WAKE",
                    "Tab " + getDisplayName(tabKey) + " sedang tidur — membangunkan otomatis...",
                    false);
                scheduleLoadTimeout(tabKey);
            }
            String url = mSavedUrls.get(tabKey);
            wv.loadUrl((url != null && isUrlMatchingTabApp(tabKey, url)) ? url : mDefaultUrls.get(tabKey));
            return;
        }

        if (Boolean.TRUE.equals(mPageLoaded.get(tabKey)) && isUrlMatchingTabApp(tabKey, wv.getUrl())) {
            cancelLoadTimeout(tabKey);
            if (action != null) action.onReady(wv);
        } else if (action != null) {
            mPendingActions.put(tabKey, action);
            emitStatus(tabKey, "LOAD",
                "Tab " + getDisplayName(tabKey) + " belum siap — menunggu halaman selesai dimuat. Jika belum login, buka [Web/Login] -> " + getDisplayName(tabKey) + ".",
                false);
            scheduleLoadTimeout(tabKey);
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    private WebView createWebView(final String tabKey) {
        WebView wv = new WebView(mActivity);
        wv.setBackgroundColor(Color.parseColor("#0D1117"));
        wv.setFocusable(true);
        wv.setFocusableInTouchMode(true);

        configureCommonSettings(wv);
        wv.addJavascriptInterface(mJsBridge, "TermuxAIBridge");

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request != null && request.getUrl() != null ? request.getUrl().toString() : null;
                if (url == null) return false;
                if (url.startsWith("intent:") || url.startsWith("android-app:")) {
                    return true;
                }
                if (isAllowedInWebView(url)) {
                    return false;
                }
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    mActivity.startActivity(i);
                } catch (Exception ignored) {}
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url == null) return;
                if ("about:blank".equals(url)) {
                    view.clearHistory();
                    return;
                }

                CookieManager.getInstance().flush();

                if (isUrlMatchingTabApp(tabKey, url)) {
                    mSavedUrls.put(tabKey, url);
                    mPageLoaded.put(tabKey, true);
                    cancelLoadTimeout(tabKey);
                    view.evaluateJavascript(AiDomScriptRegistry.getObserverBootstrapJs(tabKey), null);

                    final OnPageReadyAction pending = mPendingActions.remove(tabKey);
                    if (pending != null) {
                        emitStatus(tabKey, "READY",
                            "Tab " + getDisplayName(tabKey) + " siap — mengirim perintah otomatis...",
                            false);
                        cancelScheduledReady(tabKey);
                        Runnable r = () -> {
                            mScheduledReadyRunnables.remove(tabKey);
                            if (!Boolean.TRUE.equals(mSleeping.get(tabKey)) && mWebViews.get(tabKey) == view) {
                                pending.onReady(view);
                            }
                        };
                        mScheduledReadyRunnables.put(tabKey, r);
                        mHandler.postDelayed(r, 1200);
                    }
                } else if (mPendingActions.containsKey(tabKey)) {
                    String name = getDisplayName(tabKey);
                    emitStatus(tabKey, "LOGIN?",
                        "Tab " + name + " diarahkan ke halaman lain (kemungkinan perlu login/verifikasi). Ketuk [Web/Login] -> " + name + ".",
                        true);
                }
            }
        });

        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) {
                    return false;
                }
                closePopupWebView();

                WebView popup = new WebView(mActivity);
                popup.setBackgroundColor(Color.parseColor("#0D1117"));
                popup.setFocusable(true);
                popup.setFocusableInTouchMode(true);
                configureCommonSettings(popup);

                popup.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                        String u = req != null && req.getUrl() != null ? req.getUrl().toString() : null;
                        if (u != null && (u.startsWith("intent:") || u.startsWith("android-app:"))) {
                            return true;
                        }
                        if (u != null && !isAllowedInWebView(u)) {
                            try {
                                mActivity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
                            } catch (Exception ignored) {}
                            closePopupWebView();
                            return true;
                        }
                        return false;
                    }

                    @Override
                    public void onPageFinished(WebView v, String u) {
                        super.onPageFinished(v, u);
                        CookieManager.getInstance().flush();
                    }
                });

                popup.setWebChromeClient(new WebChromeClient() {
                    @Override
                    public void onCloseWindow(WebView window) {
                        closePopupWebView();
                    }
                });

                mPopupWebView = popup;
                mContainer.addView(popup, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                ));
                popup.requestFocus();

                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(popup);
                resultMsg.sendToTarget();
                return true;
            }
        });

        mSleeping.put(tabKey, false);
        return wv;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureCommonSettings(WebView wv) {
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUserAgentString(CHROME_ANDROID_UA);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
    }

    public void closePopupWebView() {
        if (mPopupWebView != null) {
            try {
                mContainer.removeView(mPopupWebView);
                mPopupWebView.stopLoading();
                mPopupWebView.destroy();
            } catch (Exception ignored) {}
            mPopupWebView = null;
        }
    }

    public void stopActiveGeneration() {
        mPendingActions.clear();
        for (Runnable r : mTimeoutRunnables.values()) {
            mHandler.removeCallbacks(r);
        }
        mTimeoutRunnables.clear();
        for (Runnable r : mScheduledReadyRunnables.values()) {
            mHandler.removeCallbacks(r);
        }
        mScheduledReadyRunnables.clear();
        WebView wv = mWebViews.get(mActiveTab);
        if (wv != null) {
            wv.evaluateJavascript(AiDomScriptRegistry.getStopGenerationJs(), null);
        }
    }

    public void scanModelsInActiveTab() {
        WebView wv = mWebViews.get(mActiveTab);
        if (wv != null && Boolean.TRUE.equals(mPageLoaded.get(mActiveTab))) {
            wv.evaluateJavascript(AiDomScriptRegistry.getModelScannerJs(mActiveTab), null);
        }
    }

    public void putInactiveTabsToSleep(boolean forceImmediate) {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, WebView> entry : mWebViews.entrySet()) {
            String key = entry.getKey();
            if (key.equals(mActiveTab)) continue;
            if (Boolean.TRUE.equals(mSleeping.get(key))) continue;

            Long last = mLastActive.get(key);
            boolean expired = (last != null && (now - last) >= DEEP_SLEEP_IDLE_MS);
            if (forceImmediate || expired) {
                deepSleepTab(key, entry.getValue());
            }
        }
    }

    private void deepSleepTab(String key, WebView wv) {
        if (wv == null || Boolean.TRUE.equals(mSleeping.get(key))) return;
        cancelScheduledReady(key);
        cancelLoadTimeout(key);
        mPendingActions.remove(key);
        String current = wv.getUrl();
        if (current != null && isUrlMatchingTabApp(key, current)) {
            mSavedUrls.put(key, current);
        }
        wv.stopLoading();
        wv.loadUrl("about:blank");
        wv.onPause();
        wv.setVisibility(View.GONE);
        mSleeping.put(key, true);
        mPageLoaded.put(key, false);
    }

    private void cancelScheduledReady(String tabKey) {
        Runnable r = mScheduledReadyRunnables.remove(tabKey);
        if (r != null) mHandler.removeCallbacks(r);
    }

    public boolean canActiveGoBack() {
        if (mPopupWebView != null) {
            if (mPopupWebView.canGoBack()) {
                mPopupWebView.goBack();
            } else {
                closePopupWebView();
            }
            return true;
        }
        WebView wv = mWebViews.get(mActiveTab);
        if (wv != null && wv.canGoBack()) {
            wv.goBack();
            return true;
        }
        return false;
    }

    public void onResume() {
        WebView wv = mWebViews.get(mActiveTab);
        if (wv != null) wv.onResume();
        if (mPopupWebView != null) mPopupWebView.onResume();
    }

    public void onStop() {
        CookieManager.getInstance().flush();
        putInactiveTabsToSleep(true);
    }

    public void onTrimMemory() {
        putInactiveTabsToSleep(true);
    }

    public void onDestroy() {
        mHandler.removeCallbacks(mSleepSweeper);
        for (Runnable r : mTimeoutRunnables.values()) {
            mHandler.removeCallbacks(r);
        }
        mTimeoutRunnables.clear();
        for (Runnable r : mScheduledReadyRunnables.values()) {
            mHandler.removeCallbacks(r);
        }
        mScheduledReadyRunnables.clear();
        mPendingActions.clear();
        closePopupWebView();
        for (WebView wv : mWebViews.values()) {
            if (wv != null) {
                try { mContainer.removeView(wv); } catch (Exception ignored) {}
                wv.removeJavascriptInterface("TermuxAIBridge");
                wv.stopLoading();
                wv.destroy();
            }
        }
        mWebViews.clear();
    }
}
