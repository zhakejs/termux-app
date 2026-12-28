package com.termux.app.aistudio;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Penentu peran (Role Routing) dan penyimpanan model yang terdeteksi sesuai akun pengguna.
 */
public class RoleRouterEngine {

    private static final String PREFS = "aistudio_role_config";
    private static final String KEY_PLANNER_MODEL = "planner_model";
    private static final String KEY_EXECUTOR_MODEL = "executor_model";
    private static final String KEY_SIDANG_ENABLED = "sidang_enabled";
    public static final int MAX_AUDITORS = 2;
    private static final String KEY_AUDITOR_GEMINI = "auditor_gemini";
    private static final String KEY_AUDITOR_DEEPSEEK = "auditor_deepseek";
    private static final String KEY_AUDITOR_CLAUDE = "auditor_claude";
    private static final String KEY_AUDITOR_CHATGPT = "auditor_chatgpt";
    private static final String KEY_DEEPSEEK_R1 = "deepseek_r1";
    private static final String KEY_DETECTED_MODELS = "detected_models_gemini";

    private final SharedPreferences mPrefs;

    public RoleRouterEngine(Context context) {
        this.mPrefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public String getPlannerModel() {
        return mPrefs.getString(KEY_PLANNER_MODEL, "Gemini Neon Tinggi");
    }

    public void setPlannerModel(String model) {
        if (model != null && !model.trim().isEmpty()) {
            mPrefs.edit().putString(KEY_PLANNER_MODEL, model.trim()).apply();
        }
    }

    public String getExecutorModel() {
        return mPrefs.getString(KEY_EXECUTOR_MODEL, "Gemini Neon Tugas");
    }

    public void setExecutorModel(String model) {
        if (model != null && !model.trim().isEmpty()) {
            mPrefs.edit().putString(KEY_EXECUTOR_MODEL, model.trim()).apply();
        }
    }

    public boolean isSidangModeEnabled() {
        return mPrefs.getBoolean(KEY_SIDANG_ENABLED, true);
    }

    public boolean toggleSidangMode() {
        boolean next = !isSidangModeEnabled();
        mPrefs.edit().putBoolean(KEY_SIDANG_ENABLED, next).apply();
        return next;
    }

    public boolean isDeepSeekR1Enabled() {
        return mPrefs.getBoolean(KEY_DEEPSEEK_R1, true);
    }

    public void setDeepSeekR1Enabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_DEEPSEEK_R1, enabled).apply();
    }

    public boolean isAuditorEnabled(String tabKey) {
        if (AiTabPoolManager.TAB_GEMINI.equals(tabKey)) return mPrefs.getBoolean(KEY_AUDITOR_GEMINI, true);
        if (AiTabPoolManager.TAB_CLAUDE.equals(tabKey)) return mPrefs.getBoolean(KEY_AUDITOR_CLAUDE, true);
        if (AiTabPoolManager.TAB_DEEPSEEK.equals(tabKey)) return mPrefs.getBoolean(KEY_AUDITOR_DEEPSEEK, false);
        if (AiTabPoolManager.TAB_CHATGPT.equals(tabKey)) return mPrefs.getBoolean(KEY_AUDITOR_CHATGPT, false);
        return false;
    }

    public void setAuditorEnabled(String tabKey, boolean enabled) {
        if (AiTabPoolManager.TAB_GEMINI.equals(tabKey)) {
            mPrefs.edit().putBoolean(KEY_AUDITOR_GEMINI, enabled).apply();
        } else if (AiTabPoolManager.TAB_DEEPSEEK.equals(tabKey)) {
            mPrefs.edit().putBoolean(KEY_AUDITOR_DEEPSEEK, enabled).apply();
        } else if (AiTabPoolManager.TAB_CLAUDE.equals(tabKey)) {
            mPrefs.edit().putBoolean(KEY_AUDITOR_CLAUDE, enabled).apply();
        } else if (AiTabPoolManager.TAB_CHATGPT.equals(tabKey)) {
            mPrefs.edit().putBoolean(KEY_AUDITOR_CHATGPT, enabled).apply();
        }
    }

    public List<String> getActiveAuditorQueue() {
        return getActiveAuditorQueue(null);
    }

    public List<String> getActiveAuditorQueue(String excludeTab) {
        List<String> queue = new ArrayList<>();
        String[] order = new String[] {
            AiTabPoolManager.TAB_GEMINI,
            AiTabPoolManager.TAB_CLAUDE,
            AiTabPoolManager.TAB_DEEPSEEK,
            AiTabPoolManager.TAB_CHATGPT
        };
        for (String tab : order) {
            if (tab.equals(excludeTab)) continue;
            if (isAuditorEnabled(tab)) {
                queue.add(tab);
                if (queue.size() >= MAX_AUDITORS) break;
            }
        }
        return queue;
    }

    public void saveDetectedGeminiModels(List<String> models) {
        if (models == null || models.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < models.size(); i++) {
            String item = models.get(i);
            if (item == null || item.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append("||");
            sb.append(item.trim());
        }
        if (sb.length() > 0) {
            mPrefs.edit().putString(KEY_DETECTED_MODELS, sb.toString()).apply();
        }
    }

    public List<String> getAvailableGeminiModels() {
        Set<String> set = new LinkedHashSet<>();
        set.add("Gemini Neon Tinggi");
        set.add("Gemini Neon Tugas");
        set.add("Gemini 2.5 Pro");
        set.add("Gemini 2.5 Flash");

        String saved = mPrefs.getString(KEY_DETECTED_MODELS, "");
        if (!saved.isEmpty()) {
            for (String m : Arrays.asList(saved.split("\\|\\|"))) {
                if (m != null && !m.trim().isEmpty()) set.add(m.trim());
            }
        }
        return new ArrayList<>(set);
    }

    public List<String> getAvailableAllModels() {
        Set<String> set = new LinkedHashSet<>(getAvailableGeminiModels());
        set.add("Gemini 2.0 Flash Thinking");
        set.add("Gemini 2.0 Flash");
        set.add("DeepSeek (DeepThink R1)");
        set.add("DeepSeek (V3 Chat)");
        set.add("Claude (Sonnet)");
        set.add("Claude (Opus)");
        set.add("Claude (Haiku)");
        set.add("ChatGPT (Auto)");
        set.add("ChatGPT (GPT-4o)");
        set.add("ChatGPT (o3 / Reasoning)");
        return new ArrayList<>(set);
    }

    public String resolveTabForModel(String modelLabel) {
        if (modelLabel == null) return AiTabPoolManager.TAB_GEMINI;
        String lower = modelLabel.toLowerCase();
        if (lower.startsWith("deepseek")) return AiTabPoolManager.TAB_DEEPSEEK;
        if (lower.startsWith("claude")) return AiTabPoolManager.TAB_CLAUDE;
        if (lower.startsWith("chatgpt")) return AiTabPoolManager.TAB_CHATGPT;
        return AiTabPoolManager.TAB_GEMINI;
    }

    public String resolveDomModelName(String modelLabel) {
        if (AiTabPoolManager.TAB_GEMINI.equals(resolveTabForModel(modelLabel))) {
            return modelLabel == null ? "" : modelLabel;
        }
        return "";
    }

    public boolean isDeepThinkModel(String modelLabel) {
        return modelLabel != null && modelLabel.toLowerCase().contains("deepthink");
    }
}
