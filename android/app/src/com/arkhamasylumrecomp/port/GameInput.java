package com.arkhamasylumrecomp.port;

import android.content.Context;
import android.os.Build;
import android.os.CombinedVibration;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;

import port.app.Gamepads;

/** A physical gamepad, as the game reads it on Windows.
 *
 *  The gamepad is XInput controller 0 (GameActivity.nativeGamepad; the host's xinput.c reports it), in the menus as
 *  well as in play: the game reads XInput everywhere and shows the pad's buttons when it sees one. An attached pad
 *  is announced before the title screen, which asks once whether a pad is connected ("Press START", else "Tap to
 *  Start"), and the game only polls pads it has already seen connected. Each deliberate
 *  use is told to a PadUse listener (for touch controls that hide while a controller is in use). The game's rumble
 *  (XInputSetState) drives the vibrators of the pad in hand, or the device's (see rumble). */
final class GameInput {
    private static final int PAD_UP = 0x0001, PAD_DOWN = 0x0002, PAD_LEFT = 0x0004, PAD_RIGHT = 0x0008;

    /* XINPUT_GAMEPAD: buttons from key events and from a hat D-pad, sticks with Android's y down, analog
       triggers and digital L2/R2. */
    private int padKeys, padHat;
    private float padX, padY, padRX, padRY, padLT, padRT, padKeyLT, padKeyRT;
    private boolean padPresent;
    /** The device of the last gamepad event: the one whose vibrators the rumble drives. */
    private int padDevice = -1;

    /** Told when a controller is really used (a button pressed, a stick or trigger moved well past its rest),
     *  with the device's id. */
    interface PadUse { void used(int deviceId); }
    private PadUse padUse;
    void setPadUse(PadUse listener) { padUse = listener; }
    private void padUsed(InputEvent event) {
        if (padUse != null && controllerDevice(event.getDevice())) padUse.used(event.getDeviceId());
    }

    static boolean gamepad(InputEvent event) {
        int source = event.getSource();
        return (source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
            || (source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    /** The XINPUT_GAMEPAD wButtons bit of a gamepad key; L2 and R2 are the triggers. */
    private static int padButton(int key) {
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_UP: return PAD_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return PAD_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return PAD_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return PAD_RIGHT;
            case KeyEvent.KEYCODE_BUTTON_START: return 0x0010;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return 0x0020;
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return 0x0040;
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return 0x0080;
            case KeyEvent.KEYCODE_BUTTON_L1: return 0x0100;
            case KeyEvent.KEYCODE_BUTTON_R1: return 0x0200;
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: return 0x1000;
            case KeyEvent.KEYCODE_BUTTON_B: return 0x2000;
            case KeyEvent.KEYCODE_BUTTON_X: return 0x4000;
            case KeyEvent.KEYCODE_BUTTON_Y: return 0x8000;
            default: return 0;
        }
    }

    private static float raw(MotionEvent event, int axis) {
        float value = event.getAxisValue(axis);
        return Float.isFinite(value) ? Math.max(-1, Math.min(1, value)) : 0;
    }

    private static int stick16(float value) { return Math.round(Math.max(-1, Math.min(1, value)) * 32767); }

    private void padSubmit() {
        int lt = Math.round(255 * Math.max(padLT, padKeyLT)), rt = Math.round(255 * Math.max(padRT, padKeyRT));
        GameActivity.nativeGamepad(padPresent, padKeys | padHat, lt, rt,
            stick16(padX), stick16(-padY), stick16(padRX), stick16(-padRY));
        if (padPresent && !rumblePolling && rumbleHandler != null) { rumblePolling = true; rumbleHandler.postDelayed(rumblePoll, RUMBLE_POLL_MS); }
    }

    // ------------------------------------------------------------------ rumble
    /* The game sets its motor speeds through XInputSetState; the host keeps the last ones (nativeRumble), polled
       here while a pad is present. A handheld's built-in controls often have no vibrators of their own (Android
       reports them as an external pad), so with the launcher's device_rumble (on unless set to 0) a pad without
       vibrators rumbles through the device's vibrator, both motors mixed into one strength. A one-shot outlasts
       the poll and is renewed before it ends, so a steady rumble has no gaps. */
    private static final long RUMBLE_POLL_MS = 40, RUMBLE_MS = 1000, RUMBLE_RENEW_MS = 800;
    private Handler rumbleHandler;
    private Vibrator vibrator;
    private boolean deviceRumble, rumblePolling, systemRumble;
    /* Log lines: the first rumbles, and once per pad that has no motors of its own. */
    private int rumbleMotors, rumbleLogged;
    private String deviceRumbleLogged;
    private long rumbleSince;

    void setRumble(Context context, boolean throughDevice) {
        rumbleHandler = new Handler(Looper.getMainLooper());
        vibrator = context.getSystemService(Vibrator.class);
        deviceRumble = throughDevice;
    }

    /** The launcher's device_rumble, changed while the game runs. */
    void deviceRumble(boolean on) {
        if (!on) rumble(0);
        deviceRumble = on;
    }

    private final Runnable rumblePoll = new Runnable() {
        @Override public void run() {
            rumble(padPresent ? GameActivity.nativeRumble() : 0);
            if (padPresent) rumbleHandler.postDelayed(this, RUMBLE_POLL_MS);
            else rumblePolling = false;
        }
    };

    /** The activity is paused: the vibrators stop and the poll ends until the pad is used again. */
    void rumbleOff() {
        if (rumbleHandler == null) return;
        rumbleHandler.removeCallbacks(rumblePoll);
        rumblePolling = false;
        rumble(0);
    }

    /** Left (low-frequency) motor in the high 16 bits, right in the low 16, as XInput has them. */
    private void rumble(int motors) {
        long now = SystemClock.uptimeMillis();
        if (motors == rumbleMotors && (motors == 0 || now - rumbleSince < RUMBLE_RENEW_MS)) return;
        boolean stop = motors == 0;
        rumbleMotors = motors;
        rumbleSince = now;
        InputDevice device = padDevice >= 0 ? InputDevice.getDevice(padDevice) : null;
        int left = motors >>> 16, right = motors & 0xFFFF;
        if (!stop && rumbleLogged < 3) {
            ++rumbleLogged;
            android.util.Log.i(PortConfig.LOG_TAG, "gamepad rumble " + left + "/" + right + " for " + (device == null ? "no device" : device.getName()));
        }
        if (device == null) { systemRumble(0, stop); return; }
        try {
            if (!padHasVibrator(device)) {
                if (!deviceRumble) return;
                if (!stop && !device.getDescriptor().equals(deviceRumbleLogged)) {
                    deviceRumbleLogged = device.getDescriptor();
                    android.util.Log.i(PortConfig.LOG_TAG, "gamepad rumble through the device's vibrator (" + device.getName() + " has none)");
                }
                systemRumble(Math.max(left, right), stop);
                return;
            }
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager manager = device.getVibratorManager();
                int[] ids = manager.getVibratorIds();
                if (stop) { manager.cancel(); return; }
                CombinedVibration.ParallelCombination all = CombinedVibration.startParallel();
                if (ids.length >= 2) {
                    /* A rumble pad's channels: 0 its strong (left, low-frequency) motor, 1 its weak one. */
                    if (left > 0) all.addVibrator(ids[0], rumbleShot(left));
                    if (right > 0) all.addVibrator(ids[1], rumbleShot(right));
                } else all.addVibrator(ids[0], rumbleShot(Math.max(left, right)));
                manager.vibrate(all.combine());
            } else {
                Vibrator pad = device.getVibrator();
                if (!pad.hasVibrator()) return;
                if (stop) pad.cancel(); else pad.vibrate(rumbleShot(Math.max(left, right)));
            }
        } catch (RuntimeException error) {
            android.util.Log.w(PortConfig.LOG_TAG, "gamepad rumble: " + error);
        }
    }

    private static boolean padHasVibrator(InputDevice device) {
        if (Build.VERSION.SDK_INT >= 31) return device.getVibratorManager().getVibratorIds().length > 0;
        return device.getVibrator().hasVibrator();
    }

    private void systemRumble(int speed, boolean stop) {
        if (vibrator == null || !vibrator.hasVibrator()) return;
        if (stop) { if (systemRumble) vibrator.cancel(); systemRumble = false; return; }
        systemRumble = true;
        vibrator.vibrate(rumbleShot(speed));
    }

    private static VibrationEffect rumbleShot(int speed) {
        return VibrationEffect.createOneShot(RUMBLE_MS, Math.max(1, Math.min(255, Math.round(speed * 255f / 65535f))));
    }

    /** A gamepad button: true when it was used. */
    boolean key(KeyEvent event) {
        if (!gamepad(event)) return false;
        int action = event.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false;
        boolean down = action == KeyEvent.ACTION_DOWN;
        int key = event.getKeyCode(), bit = padButton(key);
        if (controllerDevice(event.getDevice())) padDevice = event.getDeviceId();
        if (key == KeyEvent.KEYCODE_BUTTON_L2) padKeyLT = down ? 1 : 0;
        else if (key == KeyEvent.KEYCODE_BUTTON_R2) padKeyRT = down ? 1 : 0;
        else if (bit != 0) padKeys = down ? padKeys | bit : padKeys & ~bit;
        else return false;
        padPresent = true;
        padSubmit();
        if (down) padUsed(event);
        return true;
    }

    /** Gamepad sticks, triggers and a D-pad reported as a hat: true when they were used. */
    boolean motion(MotionEvent event) {
        if ((event.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK
            || event.getActionMasked() != MotionEvent.ACTION_MOVE) return false;
        if (controllerDevice(event.getDevice())) padDevice = event.getDeviceId();
        padX = raw(event, MotionEvent.AXIS_X); padY = raw(event, MotionEvent.AXIS_Y);
        padRX = raw(event, MotionEvent.AXIS_Z); padRY = raw(event, MotionEvent.AXIS_RZ);
        if (padRX == 0 && padRY == 0) { padRX = raw(event, MotionEvent.AXIS_RX); padRY = raw(event, MotionEvent.AXIS_RY); }
        padLT = Math.max(0, Math.max(raw(event, MotionEvent.AXIS_LTRIGGER), raw(event, MotionEvent.AXIS_BRAKE)));
        padRT = Math.max(0, Math.max(raw(event, MotionEvent.AXIS_RTRIGGER), raw(event, MotionEvent.AXIS_GAS)));
        float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X), hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        padHat = (hatX < -.5f ? PAD_LEFT : hatX > .5f ? PAD_RIGHT : 0) | (hatY < -.5f ? PAD_UP : hatY > .5f ? PAD_DOWN : 0);
        padPresent = true;
        padSubmit();
        float most = Math.max(Math.max(Math.abs(padX), Math.abs(padY)), Math.max(Math.abs(padRX), Math.abs(padRY)));
        if (padHat != 0 || most >= .5f || padLT >= .5f || padRT >= .5f) padUsed(event);   /* not a sensor's drift */
        return true;
    }

    /** Shows an attached controller to the game before its first event (see the class comment). */
    void announce() {
        if (padDevice < 0) padDevice = fullGamepadId();
        if (!padPresent && attached()) { padPresent = true; padSubmit(); }
    }

    /** Focus or the surface is gone: Android sends no further edges, so everything is released. */
    void release() {
        rumbleOff();
        padKeys = padHat = 0;
        padX = padY = padRX = padRY = padLT = padRT = padKeyLT = padKeyRT = 0;
        if (padPresent) { padPresent = attached(); GameActivity.nativeGamepad(padPresent, 0, 0, 0, 0, 0, 0, 0); }
    }

    /** Whether a physical gamepad or joystick is attached. Fingerprint sensors that report a joystick source
     *  are not controllers. */
    static boolean attached() {
        for (int id : InputDevice.getDeviceIds()) if (controllerDevice(InputDevice.getDevice(id))) return true;
        return false;
    }

    static boolean controllerDevice(InputDevice device) { return Gamepads.controllerDevice(device); }

    /** The id of an attached real gamepad (A and B buttons and a stick), or -1. */
    static int fullGamepadId() { return Gamepads.fullGamepadId(); }
}
