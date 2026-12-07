package com.ff8recomp;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.Choreographer;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

/**
 * Chocobo World (GitHub #28): the 2013 release's Chocobo_EN.exe, the PC version of the
 * PocketStation game, run by FF8Recomp's x86 interpreter (src/chocobo, libchocobo.so) in a
 * process of its own. Its 32 x 32 screen is drawn large, in the PocketStation's colours; the
 * d-pad and one button come from the controller (A or X is the button, the left stick works
 * too) or from touch. It shares save\chocorpg in the game folder with FF8: Boko goes there
 * from FF8's menu and comes back with what he found.
 *
 * Extras: "game" the game folder, "exe" Chocobo_EN.exe.
 */
public class ChocoboActivity extends Activity {
    static final String TAG = "FF8Chocobo";

    static { System.loadLibrary("chocobo"); }
    private static native boolean nativeStart(String gameDir, String exe);
    private static native int nativeFrame(byte[] out);
    private static native void nativeButtons(int buttons);
    private static native void nativePause(boolean paused);
    private static native void nativeQuit();
    private static native int nativeExit();

    static final int UP = 0x01, DOWN = 0x02, LEFT = 0x04, RIGHT = 0x08, ACTION = 0x10;

    private Screen screen;
    private int keys, stick, touch;
    private final byte[] lcd = new byte[32 * 32];
    private int shownFrame;
    private boolean quitting;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        screen = new Screen(this);
        setContentView(screen);
        hideBars();
        String game = getIntent().getStringExtra("game"), exe = getIntent().getStringExtra("exe");
        if (game == null || exe == null || !nativeStart(game, exe)) {
            android.widget.Toast.makeText(this, "Chocobo World could not start", android.widget.Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        Choreographer.getInstance().postFrameCallback(tick);
    }

    private void hideBars() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private final Choreographer.FrameCallback tick = new Choreographer.FrameCallback() {
        @Override public void doFrame(long t) {
            int n = nativeFrame(lcd);
            if (n != shownFrame) { shownFrame = n; screen.invalidate(); }
            int exit = nativeExit();
            if (exit >= 0 && !quitting) { quitting = true; android.util.Log.i(TAG, "it ended: " + exit); leave(); return; }
            if (!quitting) Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private void send() { nativeButtons(keys | stick | touch); }

    private boolean leaving;

    /** Asks it to close (it saves Boko on the way out, as on PC) and waits up to 4 s for that before
     *  ending: its memory lives at fixed addresses in this process, so a new start needs a new one. */
    private void leave() {
        if (leaving) return;
        leaving = quitting = true;
        nativePause(false);
        nativeQuit();
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final long until = android.os.SystemClock.uptimeMillis() + 4000;
        h.post(new Runnable() {
            @Override public void run() {
                if (nativeExit() < 0 && android.os.SystemClock.uptimeMillis() < until) { h.postDelayed(this, 50); return; }
                android.util.Log.i(TAG, nativeExit() < 0 ? "did not close in time" : "closed");
                finish();
                h.postDelayed(() -> System.exit(0), 200);
            }
        });
    }

    @Override protected void onPause() { super.onPause(); nativePause(true); }
    @Override protected void onResume() { super.onResume(); nativePause(false); hideBars(); }
    @Override public void onBackPressed() { leave(); }

    private static int bit(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_W: return UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: case KeyEvent.KEYCODE_S: return DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_A: return LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_D: return RIGHT;
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_BUTTON_X: case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_SPACE: case KeyEvent.KEYCODE_CTRL_LEFT: case KeyEvent.KEYCODE_CTRL_RIGHT:
                return ACTION;
            default: return 0;
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (code == KeyEvent.KEYCODE_BUTTON_START || code == KeyEvent.KEYCODE_BUTTON_SELECT
                || code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_ESCAPE) {
            if (e.getAction() == KeyEvent.ACTION_UP) leave();
            return true;
        }
        int b = bit(code);
        if (b == 0) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN) keys |= b; else if (e.getAction() == KeyEvent.ACTION_UP) keys &= ~b;
        send();
        return true;
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK) return super.dispatchGenericMotionEvent(e);
        float x = e.getAxisValue(MotionEvent.AXIS_X), y = e.getAxisValue(MotionEvent.AXIS_Y);
        float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X), hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
        int s = 0;
        if (x < -0.5f || hx < -0.5f) s |= LEFT;
        if (x > 0.5f || hx > 0.5f) s |= RIGHT;
        if (y < -0.5f || hy < -0.5f) s |= UP;
        if (y > 0.5f || hy > 0.5f) s |= DOWN;
        stick = s;
        send();
        return true;
    }

    /** The PocketStation: its screen in the middle, a d-pad on the left, the button on the right. */
    private final class Screen extends View {
        private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG), glass = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(), key = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF lcdBox = new RectF(), padBox = new RectF(), btnBox = new RectF(), exitBox = new RectF();

        Screen(Context c) {
            super(c);
            setBackgroundColor(0xFF101010);
            body.setColor(0xFFD9D6CF);
            glass.setColor(0xFF9DA88F);
            dot.setColor(0xFF1F2A1C);
            key.setColor(0xFF4A4A4A);
            label.setColor(0xFF5A5A5A);
            label.setTextAlign(Paint.Align.CENTER);
            setFocusable(true);
            if (android.os.Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false);   /* no outline when keys are pressed */
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            float s = Math.min(h * 0.86f, w * 0.48f);
            lcdBox.set((w - s) / 2f, (h - s) / 2f, (w + s) / 2f, (h + s) / 2f);
            float pad = Math.min(h * 0.42f, (w - s) / 2f * 0.7f);
            float cx = (w - s) / 4f, cy = h * 0.55f;
            padBox.set(cx - pad / 2, cy - pad / 2, cx + pad / 2, cy + pad / 2);
            float br = pad * 0.28f, bx = w - (w - s) / 4f;
            btnBox.set(bx - br, cy - br, bx + br, cy + br);
            float e = h * 0.07f;
            exitBox.set(w - e * 2.6f, e * 0.4f, w - e * 0.4f, e * 1.4f);
            label.setTextSize(e * 0.5f);
        }

        @Override protected void onDraw(Canvas c) {
            float r = lcdBox.width() * 0.06f;
            RectF bezel = new RectF(lcdBox.left - r, lcdBox.top - r, lcdBox.right + r, lcdBox.bottom + r);
            c.drawRoundRect(bezel, r * 1.5f, r * 1.5f, body);
            c.drawRect(lcdBox, glass);
            float cell = lcdBox.width() / 32f, gap = Math.max(1f, cell * 0.12f);
            for (int y = 0; y < 32; y++) for (int x = 0; x < 32; x++)
                if (lcd[y * 32 + x] != 0)
                    c.drawRect(lcdBox.left + x * cell + gap / 2, lcdBox.top + y * cell + gap / 2,
                               lcdBox.left + (x + 1) * cell - gap / 2, lcdBox.top + (y + 1) * cell - gap / 2, dot);
            // touch controls
            float t = padBox.width() / 3f;
            key.setAlpha((touch & (UP | DOWN | LEFT | RIGHT)) != 0 ? 255 : 150);
            c.drawRoundRect(new RectF(padBox.left + t, padBox.top, padBox.left + 2 * t, padBox.bottom), t * 0.2f, t * 0.2f, key);
            c.drawRoundRect(new RectF(padBox.left, padBox.top + t, padBox.right, padBox.top + 2 * t), t * 0.2f, t * 0.2f, key);
            key.setAlpha((touch & ACTION) != 0 ? 255 : 150);
            c.drawOval(btnBox, key);
            c.drawText("Exit", exitBox.centerX(), exitBox.centerY() + label.getTextSize() / 3, label);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int t = 0;
            int act = e.getActionMasked();
            for (int i = 0; i < e.getPointerCount(); i++) {
                if ((act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_POINTER_UP) && i == e.getActionIndex()) continue;
                if (act == MotionEvent.ACTION_CANCEL) break;
                float x = e.getX(i), y = e.getY(i);
                if (act == MotionEvent.ACTION_UP && exitBox.contains(x, y)) { leave(); return true; }
                RectF near = new RectF(padBox); near.inset(-padBox.width() * 0.25f, -padBox.height() * 0.25f);
                if (near.contains(x, y)) {
                    float dx = x - padBox.centerX(), dy = y - padBox.centerY(), dead = padBox.width() * 0.12f;
                    if (Math.abs(dx) > dead && Math.abs(dx) >= Math.abs(dy) * 0.5f) t |= dx < 0 ? LEFT : RIGHT;
                    if (Math.abs(dy) > dead && Math.abs(dy) >= Math.abs(dx) * 0.5f) t |= dy < 0 ? UP : DOWN;
                }
                RectF bn = new RectF(btnBox); bn.inset(-btnBox.width() * 0.4f, -btnBox.height() * 0.4f);
                if (bn.contains(x, y)) t |= ACTION;
            }
            if (act == MotionEvent.ACTION_UP && exitBox.contains(e.getX(), e.getY())) { leave(); return true; }
            if (t != touch) { touch = t; send(); invalidate(); }
            return true;
        }
    }
}
