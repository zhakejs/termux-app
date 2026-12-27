package com.termux.app.aistudio;

import android.app.Service;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import com.termux.app.TermuxActivity;

/**
 * Tombol melayang opsional (Floating Bubble) untuk memanggil Termux AI Studio
 * dari layar mana pun sambil tetap mempertahankan Gemini sebagai asisten default.
 * Tap = buka Termux AI Studio, Geser = pindah posisi, Tahan lama = tutup bubble.
 */
public class AiStudioFloatingButtonService extends Service {

    private static volatile boolean sRunning = false;

    private WindowManager mWindowManager;
    private TextView mBubbleView;
    private WindowManager.LayoutParams mParams;

    public static boolean isRunning() {
        return sRunning;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }

        mWindowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (mWindowManager == null) {
            stopSelf();
            return;
        }

        float density = getResources().getDisplayMetrics().density;
        int size = Math.round(46 * density);

        mBubbleView = new TextView(this);
        mBubbleView.setText(">_");
        mBubbleView.setTextColor(Color.parseColor("#4FD1C5"));
        mBubbleView.setTextSize(14f);
        mBubbleView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        mBubbleView.setGravity(Gravity.CENTER);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor("#E6161B26"));
        bg.setStroke(Math.round(2 * density), Color.parseColor("#4FD1C5"));
        mBubbleView.setBackground(bg);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            mBubbleView.setElevation(8 * density);
        }

        int layoutType = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            : WindowManager.LayoutParams.TYPE_PHONE;

        mParams = new WindowManager.LayoutParams(
            size,
            size,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        );
        mParams.gravity = Gravity.TOP | Gravity.START;
        mParams.x = Math.round(12 * density);
        mParams.y = Math.round(220 * density);

        mBubbleView.setOnTouchListener(new View.OnTouchListener() {
            private int startX, startY;
            private float touchX, touchY;
            private long downTime;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = mParams.x;
                        startY = mParams.y;
                        touchX = event.getRawX();
                        touchY = event.getRawY();
                        downTime = System.currentTimeMillis();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = Math.round(event.getRawX() - touchX);
                        int dy = Math.round(event.getRawY() - touchY);
                        if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                            moved = true;
                        }
                        mParams.x = startX + dx;
                        mParams.y = startY + dy;
                        try {
                            mWindowManager.updateViewLayout(mBubbleView, mParams);
                        } catch (Exception ignored) {}
                        return true;
                    case MotionEvent.ACTION_UP:
                        long held = System.currentTimeMillis() - downTime;
                        if (!moved) {
                            if (held >= 700) {
                                stopSelf();
                            } else {
                                openAiStudio();
                            }
                        }
                        return true;
                }
                return false;
            }
        });

        try {
            mWindowManager.addView(mBubbleView, mParams);
            sRunning = true;
        } catch (Exception e) {
            sRunning = false;
            stopSelf();
        }
    }

    private void openAiStudio() {
        Intent i = new Intent(this, TermuxActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_SINGLE_TOP
            | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try {
            startActivity(i);
        } catch (Exception ignored) {}
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        if (mWindowManager != null && mBubbleView != null) {
            try {
                mWindowManager.removeView(mBubbleView);
            } catch (Exception ignored) {}
            mBubbleView = null;
        }
        super.onDestroy();
    }
}
