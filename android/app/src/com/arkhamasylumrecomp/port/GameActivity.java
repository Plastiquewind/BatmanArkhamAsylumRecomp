package com.arkhamasylumrecomp.port;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.arkhamasylumrecomp.port.launcher.Launch;
import port.app.FpsCounter;
import port.app.FpsOverlay;
import port.app.MenuOption;
import port.app.OverlayMenu;
import port.app.PadLayouts;
import port.app.SystemInfo;
import port.app.TouchPad;

/** The game's activity: the launcher starts it with the chosen renderer and folders (Launch), it loads the native
 *  library (the lifted game and the Win32 host), hands it the surface and the userdata folder, and reports the
 *  game's state back to the launcher. The gamepad goes through GameInput, the touch screen through TouchPad (the
 *  on-screen pad in play, the mouse in the front end and the pause menu). */
public final class GameActivity extends Activity implements SurfaceHolder.Callback {
    /* The host's entry points (android-win32-d3d9-host, host/android_main.c); PORT_JNI in port_game.h must name
       this package and class. */
    static native void nativeSurface(Surface surface);
    static native int nativeConfigure(int fps, int queryWaitUs, int precacheWaitUs, boolean benchmark);
    static native int nativeStart(String userdata, String renderer, boolean fixedSeed, int renderWidth, int renderHeight, int executionMode);
    static native int nativeStatus();
    static native void nativePause(boolean paused);
    /** Stops the game after its current frame, for the settings menu over it. */
    static native void nativeHold(boolean hold);
    /** The frame limit from the next frame on. */
    static native void nativeFpsLimit(int fps);
    /** The right stick's camera speed, percent of the game's own (android/game/asylum_objects.c). */
    static native void nativeCameraSpeed(int percent);
    static native void nativeKey(int vk, boolean down);
    static native boolean nativeGamepad(boolean present, int buttons, int leftTrigger, int rightTrigger,
                                        int leftX, int leftY, int rightX, int rightY);
    /** The game's XInput rumble (XInputSetState): left motor in the high 16 bits, right in the low 16; 0 when the
     *  game has stopped it. */
    static native int nativeRumble();
    static native long nativeFrameTimes(int[] intervalsUs);
    static native String nativeGpuStrings();
    static native boolean nativePointer(float x, float y, boolean relative);
    static native void nativeButton(boolean down);
    /** The player's situation from the game's objects (android/game/asylum_objects.c): PORT_STATE_* bits, -1
     *  before the game can be read. */
    static native int nativeTouchPadState();
    /** The on-screen pad's XINPUT_GAMEPAD (TouchPad): merged into controller 0 while active. */
    static native boolean nativeTouchPad(boolean active, int buttons, int leftTrigger, int rightTrigger,
                                         int leftX, int leftY, int rightX, int rightY);
    /** The mouse wheel (WHEEL_DELTA 120 a notch, positive away from the user): menu swipes (TouchPad). */
    static native void nativeMouseWheel(int delta);

    private final Handler handler = new Handler();
    private final GameInput input = new GameInput();
    private Launch launch;
    private FrameLayout root;
    private TextView status;
    private FpsOverlay fpsOverlay;
    private TouchPad touchPad;
    private TouchPad.Options padOptions;
    private OverlayMenu overlay;
    private int fpsLimit;
    private String fpsCounter;
    private android.widget.ImageView splash;
    private boolean surfaceReady, started;
    private int displayWidth, displayHeight;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        SurfaceView surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        status = new TextView(this);
        status.setTextColor(0xFFFFFFFF);
        status.setGravity(Gravity.CENTER);
        status.setText("Loading…");
        root.addView(status, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        System.loadLibrary(PortConfig.LIBRARY);
        try {
            launch = Launch.attach(this);   /* before native code: PORT_* in the process environment */
        } catch (RuntimeException noLauncher) {
            android.util.Log.w(PortConfig.LOG_TAG, "launcher: " + noLauncher);
        }
        try {
            PortCrypto.init(getExternalFilesDir(null));
        } catch (IOException error) {
            refuse("Game storage: " + error.getMessage());
            return;
        }
        SystemInfo.gpuStrings = GameActivity::nativeGpuStrings;
        /* The on-screen pad (port.json: touch_controls, touch_controls_alpha, in the environment once Launch.attach
           ran) shows only without a controller in "auto"; for tests the intent extra "touchControls" set to "always"
           shows it with one too and wins over the option (am start ... --es touchControls always). */
        String touchOption = getIntent().getStringExtra("touchControls");
        if (touchOption == null) touchOption = android.system.Os.getenv("PORT_OPTION_TOUCH_CONTROLS");
        int touchAlpha = 100;
        try {
            String alphaOption = android.system.Os.getenv("PORT_OPTION_TOUCH_CONTROLS_ALPHA");
            if (alphaOption != null) touchAlpha = Integer.parseInt(alphaOption.trim());
        } catch (NumberFormatException ignored) { }
        TouchPad.Options pad = new TouchPad.Options();
        pad.mode = touchOption != null ? touchOption : "auto";
        pad.alphaPercent = touchAlpha;
        /* Crouch is RT held: a double tap on RT keeps it held until RT is tapped again, except while LT aims (RT
           throws then, and quick throws must not latch). */
        pad.latch = TouchPad.RT;
        pad.latchBlockedBy = TouchPad.LT;
        /* touch_camera: the right stick where the finger lands ("stick") or the finger's swipe ("swipe") */
        pad.camera = TouchPad.Options.camera(android.system.Os.getenv("PORT_OPTION_TOUCH_CAMERA"));
        /* The player's own layout, next to the saves in userdata, so a copy of that folder has it too. */
        pad.layouts = new PadLayouts(new File(getExternalFilesDir(null), "userdata/touch-layout.txt"));
        touchPad = new TouchPad(this, new TouchPad.Host() {
            @Override public int gameState() { return nativeTouchPadState(); }
            @Override public void pad(boolean active, int buttons, int leftTrigger, int rightTrigger, int lx, int ly, int rx, int ry) {
                nativeTouchPad(active, buttons, leftTrigger, rightTrigger, lx, ly, rx, ry);
            }
            @Override public void pointer(float x, float y) { nativePointer(x, y, false); }
            @Override public void mouseButton(boolean down) { nativeButton(down); }
            @Override public void mouseWheel(int delta) { nativeMouseWheel(delta); }
        }, pad);
        padOptions = pad;
        root.addView(touchPad, 1, new FrameLayout.LayoutParams(-1, -1));
        input.setPadUse(touchPad::padUsed);
        /* The PC game's splash (BmGame/Splash/PC/Splash.bmp, composed at build time by tools/launcher_art.py) from
           Play until the game's first frame, over the surface and the touch controls. */
        int splashImage = getResources().getIdentifier("game_splash", "drawable", getPackageName());
        if (splashImage != 0) {
            splash = new android.widget.ImageView(this);
            splash.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            splash.setImageResource(splashImage);
            splash.setBackgroundColor(0xFF000000);
            root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
        }
    }

    /** The frame cap: the launcher's "fps_limit" (a number, or "display" for the screen's highest rate), never
     *  above the screen's highest rate; 60 without the launcher. The host limits frames to it with every renderer. */
    private static String option(String key) {
        return android.system.Os.getenv("PORT_OPTION_" + key.toUpperCase(java.util.Locale.ROOT));
    }

    private int fpsLimit() { return fpsLimit(android.system.Os.getenv("PORT_OPTION_FPS_LIMIT")); }

    private int fpsLimit(String chosen) {
        android.view.Display display = getWindowManager().getDefaultDisplay();
        float highest = display.getRefreshRate();
        for (android.view.Display.Mode mode : display.getSupportedModes())
            if (mode.getPhysicalWidth() == display.getMode().getPhysicalWidth()
                && mode.getPhysicalHeight() == display.getMode().getPhysicalHeight())
                highest = Math.max(highest, mode.getRefreshRate());
        int top = Math.max(30, Math.round(highest));
        if ("display".equals(chosen)) return top;
        if (chosen != null && chosen.matches("[0-9]{1,3}")) return Math.max(10, Math.min(Integer.parseInt(chosen), top));
        return Math.min(60, top);
    }

    /* A gamepad connected or removed: the on-screen pad hides or comes back, and the game is told. */
    private final android.hardware.input.InputManager.InputDeviceListener devices =
        new android.hardware.input.InputManager.InputDeviceListener() {
            @Override public void onInputDeviceAdded(int id) {
                if (touchPad != null) touchPad.deviceAdded(id);
                if (started) input.announce();
            }
            @Override public void onInputDeviceChanged(int id) { }
            @Override public void onInputDeviceRemoved(int id) {
                if (touchPad != null) touchPad.deviceRemoved();
                if (started) input.release();
            }
        };

    private void startIfReady() {
        if (started || !surfaceReady || displayWidth == 0) return;
        File userdata = new File(getExternalFilesDir(null), "userdata");
        if (!userdata.isDirectory() && !userdata.mkdirs()) { refuse("Cannot create " + userdata); return; }
        try {
            if (AsylumConfig.prepare(userdata)) android.util.Log.i(PortConfig.LOG_TAG, "UserEngine.ini written (language)");
            /* The launcher's resolution, graphics, language and frame cap go into the game's own settings; "game"
               (or a start without the launcher) leaves the game's resolution and restores its graphics settings. */
            int written = AsylumConfig.apply(userdata, android.system.Os.getenv("PORT_OPTION_RESOLUTION"),
                android.system.Os.getenv("PORT_OPTION_GAME_LANGUAGE"),
                /* The menu can raise the cap while the game runs: its own smoother then allows the display's rate. */
                launch != null && launch.overlayMenu() ? fpsLimit("display") : fpsLimit(), displayWidth, displayHeight);
            written += AsylumConfig.graphics(userdata, GameActivity::option);
            String camera = android.system.Os.getenv("PORT_OPTION_CAMERA_SENSITIVITY");
            try {
                if (camera != null && !camera.trim().isEmpty() && AsylumConfig.cameraSpeed(userdata, Integer.parseInt(camera.trim()))) ++written;
            } catch (NumberFormatException ignored) { }
            android.util.Log.i(PortConfig.LOG_TAG, "launcher options: resolution " + android.system.Os.getenv("PORT_OPTION_RESOLUTION")
                + ", graphics " + android.system.Os.getenv("PORT_OPTION_GRAPHICS") + ", language "
                + android.system.Os.getenv("PORT_OPTION_GAME_LANGUAGE") + ", fps " + fpsLimit() + ", camera " + camera
                + ": " + written + " settings file(s) changed");
        } catch (IOException error) {
            refuse("Could not prepare the game's settings: " + error.getMessage());
            return;
        }
        String renderer = launch != null && launch.renderer() != null ? launch.renderer() : "gles";
        /* DXVK on PanVK: shadow volumes limit their render pass to the tiles they can touch (panvk_tuning.h), as in the
           Arkham City port (same engine family). Not measured in this game yet; userdata/env.txt can say otherwise. */
        if ("dxvk-panvk".equals(renderer)) {
            try { android.system.Os.setenv("VOID_SHADOW_VOLUME_BOXES", "1", true); }
            catch (android.system.ErrnoException error) { android.util.Log.w(PortConfig.LOG_TAG, "PanVK setting: " + error); }
        }
        int error = nativeConfigure(fpsLimit(), getIntent().getIntExtra("queryWaitUs", 0), getIntent().getIntExtra("precacheWaitUs", 50), false);
        if (error == 0) error = nativeStart(userdata.getAbsolutePath(), renderer, false, displayWidth, displayHeight, 0);
        if (error != 0) { refuse("Could not start the game thread: " + error); return; }
        started = true;
        input.setRumble(this, !"0".equals(android.system.Os.getenv("PORT_OPTION_DEVICE_RUMBLE")));
        input.announce();
        if (touchPad != null) touchPad.start();
        if (launch != null) launch.starting();
        fpsLimit = fpsLimit();
        showCounter(android.system.Os.getenv("PORT_OPTION_FPS_COUNTER"));
        handler.post(progress);
    }

    /** The FPS counter in one of its modes (fps_counter), in place of the one that shows. */
    private void showCounter(String option) {
        if (fpsOverlay != null) {
            fpsOverlay.stop();
            root.removeView(fpsOverlay);
            fpsOverlay = null;
        }
        fpsCounter = option;
        String renderer = launch != null && launch.renderer() != null ? launch.renderer() : "gles";
        int counter = FpsCounter.mode(option, FpsCounter.OFF);
        if (counter != FpsCounter.OFF) {
            float scale = FpsCounter.hudScale(getResources().getDisplayMetrics().density);
            if (counter == FpsCounter.FRAME_RATE) fpsOverlay = FpsOverlay.frameRateOnly(this, scale, GameActivity::nativeFrameTimes);
            else fpsOverlay = new FpsOverlay(this, scale, GameActivity::nativeFrameTimes, counter == FpsCounter.SYSTEM
                ? new SystemInfo(this, renderer, displayWidth, displayHeight, fpsLimit,
                    getDisplay() != null ? getDisplay().getRefreshRate() : 0) : null);
            root.addView(fpsOverlay, 1, new FrameLayout.LayoutParams(-1, -1));
            fpsOverlay.start();
        }
    }

    /** The settings menu over the running game (port.json: app.overlayMenu), from the game's first frame on. */
    private void addOverlay() {
        List<MenuOption> entries = new ArrayList<>();
        for (Map<String, Object> option : launch.overlayOptions()) entries.add(MenuOption.of(option));
        overlay = new OverlayMenu(this, launch.language(), launch.overlayStyle(), entries, new OverlayMenu.Host() {
            @Override public boolean opened(boolean open) {
                input.release();
                if (open) touchPad.stop(); else { touchPad.start(); input.announce(); }
                if (fpsOverlay != null) { if (open) fpsOverlay.stop(); else fpsOverlay.start(); }   // not the pause's rate
                nativePause(open);
                nativeHold(open);
                return true;
            }
            @Override public boolean live(String key) {
                switch (key) {
                    case "touch_controls": case "touch_controls_alpha": case "touch_camera": case "device_rumble":
                    case "fps_limit": case "fps_counter": case "camera_sensitivity": return true;
                    default: return false;
                }
            }
            @Override public void apply(String key, String value) {
                switch (key) {
                    case "touch_controls": padOptions.mode = value; break;
                    case "touch_controls_alpha": padOptions.alphaPercent = Integer.parseInt(value); break;
                    case "touch_camera": padOptions.camera = TouchPad.Options.camera(value); break;
                    case "device_rumble": input.deviceRumble("1".equals(value)); return;
                    case "camera_sensitivity": nativeCameraSpeed(Integer.parseInt(value)); return;
                    case "fps_counter": showCounter(value); return;
                    case "fps_limit":
                        fpsLimit = fpsLimit(value);
                        nativeFpsLimit(fpsLimit);
                        if (FpsCounter.mode(fpsCounter, FpsCounter.OFF) == FpsCounter.SYSTEM) showCounter(fpsCounter);   // it names the limit
                        return;
                    default: return;
                }
                touchPad.apply(padOptions);
            }
            @Override public void save(String key, String value) { launch.setOption(key, value); }
            @Override public boolean preview(String key, boolean on) {
                if (!key.equals("touch_controls_alpha")) return false;
                touchPad.preview(on);
                return true;
            }
            @Override public TouchPad pad() { return touchPad; }
            @Override public void gameKey(KeyEvent event) { GameActivity.this.gameKey(event); }
            @Override public boolean free(int left, int top, int right, int bottom) { return touchPad.free(left, top, right, bottom); }
        });
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
    }

    private boolean menuOpen() { return overlay != null && overlay.isOpen(); }

    /** The game's state twice a second: Integer.MAX_VALUE once a frame was shown, MIN_VALUE while it runs
     *  without one, else its exit code. */
    private final Runnable progress = new Runnable() {
        @Override public void run() {
            int result = nativeStatus();
            if (result == Integer.MAX_VALUE) {
                status.setVisibility(View.GONE);
                if (splash != null) {
                    android.widget.ImageView shown = splash;
                    splash = null;
                    shown.animate().alpha(0f).setDuration(250).withEndAction(() -> root.removeView(shown)).start();
                }
                if (launch != null) launch.firstFrame(root);
                if (overlay == null && launch != null && launch.overlayMenu()) addOverlay();
            } else if (result != Integer.MIN_VALUE) {
                if (launch != null) launch.exited(result);
                status.setText("The game stopped: code " + result + ". Log: userdata/" + PortConfig.LOG_FILE);
                status.setVisibility(View.VISIBLE);
                return;
            }
            handler.postDelayed(this, 500);
        }
    };

    private void refuse(String message) {
        if (launch != null) launch.failed(message);
        status.setText(message);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) { nativeSurface(holder.getSurface()); surfaceReady = true; startIfReady(); }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        displayWidth = width;
        displayHeight = height;
        nativeSurface(holder.getSurface());
        startIfReady();
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { surfaceReady = false; input.release(); nativeSurface(null); }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!started) return;
        if (focused) input.announce(); else input.release();
    }
    @Override protected void onResume() {
        super.onResume();
        ((android.hardware.input.InputManager) getSystemService(INPUT_SERVICE)).registerInputDeviceListener(devices, handler);
        nativePause(menuOpen());
        if (fpsOverlay != null && !menuOpen()) fpsOverlay.start();
        if (touchPad != null && started && !menuOpen()) touchPad.start();
    }
    @Override protected void onPause() {
        ((android.hardware.input.InputManager) getSystemService(INPUT_SERVICE)).unregisterInputDeviceListener(devices);
        if (touchPad != null) touchPad.stop();
        if (fpsOverlay != null) fpsOverlay.stop();
        input.rumbleOff();
        nativePause(true);
        super.onPause();
    }
    @Override protected void onDestroy() { handler.removeCallbacks(progress); if (overlay != null) nativeHold(false); super.onDestroy(); }

    /** Gamepad buttons go to the game as XInput (GameInput); keyboard keys as Windows virtual-key codes. */
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (overlay != null && overlay.key(event)) return true;
        return gameKey(event) || super.dispatchKeyEvent(event);
    }

    private boolean gameKey(KeyEvent event) {
        if (started && input.key(event)) return true;
        int vk = virtualKey(event.getKeyCode());
        if (vk != 0 && started) {
            nativeKey(vk, event.getAction() == KeyEvent.ACTION_DOWN);
            return true;
        }
        return false;
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (overlay != null && overlay.motion(event)) return true;
        if (started && input.motion(event)) return true;
        return super.dispatchGenericMotionEvent(event);
    }

    private static int virtualKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_ESCAPE: case KeyEvent.KEYCODE_BACK: return 0x1B;
            case KeyEvent.KEYCODE_ENTER: return 0x0D;
            case KeyEvent.KEYCODE_SPACE: return 0x20;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0x25;
            case KeyEvent.KEYCODE_DPAD_UP: return 0x26;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0x27;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0x28;
            default:
                if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) return 'A' + keyCode - KeyEvent.KEYCODE_A;
                if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) return '0' + keyCode - KeyEvent.KEYCODE_0;
                return 0;
        }
    }
}
