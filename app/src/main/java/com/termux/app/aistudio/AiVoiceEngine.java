package com.termux.app.aistudio;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.speech.tts.TextToSpeech;

import java.util.Locale;

/**
 * Mesin suara (Text-to-Speech Bahasa Indonesia) untuk membacakan ringkasan jawaban AI
 * secara otomatis, tanpa membacakan blok kode mentah atau simbol markdown.
 */
public class AiVoiceEngine implements TextToSpeech.OnInitListener {

    private static final String PREFS = "aistudio_voice_prefs";
    private static final String KEY_ENABLED = "voice_enabled";

    private final SharedPreferences mPrefs;
    private volatile TextToSpeech mTts;
    private volatile boolean mReady = false;

    public AiVoiceEngine(Context context) {
        this.mPrefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            this.mTts = new TextToSpeech(context.getApplicationContext(), this);
        } catch (Exception ignored) {
            this.mTts = null;
        }
    }

    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS || mTts == null) {
            mReady = false;
            return;
        }
        int res = mTts.setLanguage(new Locale("id", "ID"));
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            mTts.setLanguage(Locale.getDefault());
        }
        mTts.setSpeechRate(1.05f);
        mReady = true;
    }

    public boolean isEnabled() {
        return mPrefs.getBoolean(KEY_ENABLED, true);
    }

    public boolean toggleEnabled() {
        boolean next = !isEnabled();
        mPrefs.edit().putBoolean(KEY_ENABLED, next).apply();
        if (!next) stop();
        return next;
    }

    public void speakAiReply(String rawText) {
        TextToSpeech tts = mTts;
        if (!isEnabled() || !mReady || tts == null || rawText == null) return;
        String clean = sanitizeForSpeech(rawText);
        if (clean.isEmpty()) return;
        if (clean.length() > 380) {
            clean = clean.substring(0, 380) + ".";
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "aistudio_reply");
            } else {
                //noinspection deprecation
                tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null);
            }
        } catch (Exception ignored) {}
    }

    public void stop() {
        if (mTts != null) {
            try {
                mTts.stop();
            } catch (Exception ignored) {}
        }
    }

    public void destroy() {
        mReady = false;
        if (mTts != null) {
            try {
                mTts.stop();
                mTts.shutdown();
            } catch (Exception ignored) {}
            mTts = null;
        }
    }

    private static String sanitizeForSpeech(String text) {
        String s = text;
        // Hapus blok kode ```...``` agar TTS tidak membacakan kode panjang
        s = s.replaceAll("(?s)```.*?```", " Kode sudah disiapkan di terminal. ");
        // Hapus inline code, URL, dan simbol markdown
        s = s.replaceAll("https?://\\S+", "");
        s = s.replaceAll("[`*_#>|\\[\\]]", " ");
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }
}
