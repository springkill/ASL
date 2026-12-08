package io.github.mekhontsev.magicdesk;

import android.accessibilityservice.AccessibilityService;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.io.IOException;

/** Key-only pre-policy filtering; never requests window content or accessibility events. */
public final class DesktopShortcutService extends AccessibilityService
        implements InputManager.InputDeviceListener {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile DesktopShortcutService sInstance;
    private static volatile int sTargetDisplay = Display.INVALID_DISPLAY;
    private static volatile boolean sDesktop;
    private final Map<Integer, KeyboardShortcutStateMachine> mKeyboards = new HashMap<>();
    private final Map<Integer, HostedKeyboardShortcuts> mHostedKeyboards = new HashMap<>();
    private volatile long mShortcutCount;
    private volatile long mHostedKeyCount;
    private volatile Set<Integer> mRoutedKeyboards = Set.of();
    private int mDeviceGeneration;

    static void setTargetDisplay(final int displayId) {
        setTargetDisplay(displayId, false);
    }

    static void setTargetDisplay(final int displayId, final boolean desktop) {
        final boolean changed = sTargetDisplay != displayId || sDesktop != desktop;
        sTargetDisplay = displayId;
        sDesktop = desktop;
        final Runnable update = () -> {
            final DesktopShortcutService service = sInstance;
            if (service != null) {
                if (changed) service.clearKeys();
                service.refreshRouting();
            }
        };
        if (Looper.myLooper() == MAIN.getLooper()) update.run();
        else MAIN.post(update);
    }

    private static final Set<Runnable> AVAILABILITY_LISTENERS =
            new java.util.concurrent.CopyOnWriteArraySet<>();

    /** Notified on the main thread when the overlay owner connects or goes away. */
    static void addAvailabilityListener(final Runnable listener) {
        if (listener != null) AVAILABILITY_LISTENERS.add(listener);
    }

    static void removeAvailabilityListener(final Runnable listener) {
        AVAILABILITY_LISTENERS.remove(listener);
    }

    static boolean isOverlayAvailable() {
        return sInstance != null;
    }

    /** Opens Android's power dialog through the accessibility global action. */
    static void showPowerDialog() {
        MAIN.post(() -> {
            final DesktopShortcutService service = sInstance;
            if (service != null) service.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
        });
    }

    private static void notifyAvailability() {
        for (final Runnable listener : AVAILABILITY_LISTENERS) MAIN.post(listener);
    }

    static boolean isReady() {
        return sInstance != null && sTargetDisplay >= 0 && sDesktop;
    }

    static android.content.Context switcherContext(int displayId) {
        final DesktopShortcutService service = sInstance;
        if (service == null) return null;
        final Display display = service.getSystemService(android.hardware.display.DisplayManager.class).getDisplay(displayId);
        return display == null ? null : service.createDisplayContext(display)
                .createWindowContext(android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null);
    }

    static DesktopInputDiagnostics.BridgeSnapshot captureDiagnostics() {
        final DesktopShortcutService service = sInstance;
        return new DesktopInputDiagnostics.BridgeSnapshot(
                service != null, service != null && sTargetDisplay >= 0, 0,
                "mechanism=accessibility-key-filter, devices="
                        + (service == null ? Set.of() : service.mRoutedKeyboards)
                        + ", mode=" + (sDesktop ? "desktop" : "display-control") + ", shortcuts="
                        + (service == null ? 0 : service.mShortcutCount)
                        + ", hostedConsumedKeys=" + (service == null ? 0 : service.mHostedKeyCount),
                service == null ? "service not connected" : "");
    }

    @Override
    protected void onServiceConnected() {
        sInstance = this;
        getSystemService(InputManager.class).registerInputDeviceListener(this, MAIN);
        refreshRouting();
        notifyAvailability();
    }

    @Override
    protected boolean onKeyEvent(final KeyEvent event) {
        if (event == null
                || (event.getAction() != KeyEvent.ACTION_DOWN
                        && event.getAction() != KeyEvent.ACTION_UP)) return false;
        final InputDevice device = event.getDevice();
        if (sTargetDisplay < 0 || device == null || device.isVirtual() || !device.isExternal()
                || !mRoutedKeyboards.contains(event.getDeviceId())) {
            HostedKeyboardShortcuts previous = mHostedKeyboards.get(event.getDeviceId());
            return previous != null && previous.accept(event, true, () -> null);
        }
        final KeyboardShortcutStateMachine keyboard = mKeyboards.computeIfAbsent(
                event.getDeviceId(), id -> new KeyboardShortcutStateMachine());
        final KeyboardShortcutStateMachine.Result result = keyboard.accept(
                event.getKeyCode(), event.getAction() == KeyEvent.ACTION_DOWN,
                event.getRepeatCount(), event.isCtrlPressed(), event.isAltPressed(),
                event.isShiftPressed(), event.isMetaPressed(), sDesktop);
        final HostedKeyboardShortcuts hosted = mHostedKeyboards.computeIfAbsent(
                event.getDeviceId(), id -> new HostedKeyboardShortcuts());
        final boolean reserved = sDesktop || result.consumed
                || result.action != KeyboardShortcutStateMachine.Action.NONE;
        final boolean delivered = hosted.accept(event, reserved,
                () -> BuiltInWindowRegistry.hostedKeyboardShortcuts(sTargetDisplay));
        if (delivered) mHostedKeyCount++;
        if (result.action != KeyboardShortcutStateMachine.Action.NONE) {
            mShortcutCount++;
            DesktopShortcutActions.dispatch(result.action);
        }
        return result.consumed || delivered;
    }

    @Override public void onAccessibilityEvent(final AccessibilityEvent event) {}
    @Override public void onInterrupt() { clearKeys(); }
    @Override public void onInputDeviceAdded(final int id) { refreshRouting(); }
    @Override public void onInputDeviceChanged(final int id) { refreshRouting(); }

    @Override
    public void onInputDeviceRemoved(final int id) {
        final KeyboardShortcutStateMachine keyboard = mKeyboards.remove(id);
        final HostedKeyboardShortcuts hosted = mHostedKeyboards.remove(id);
        if (hosted != null) hosted.cancel();
        if (keyboard != null && keyboard.reset()) cancelSelections();
        refreshRouting();
    }

    @Override
    public void onDestroy() {
        getSystemService(InputManager.class).unregisterInputDeviceListener(this);
        if (sInstance == this) sInstance = null;
        clearKeys();
        notifyAvailability();
        super.onDestroy();
    }

    private void clearKeys() {
        for (HostedKeyboardShortcuts hosted : mHostedKeyboards.values()) hosted.cancel();
        boolean cancel = false;
        for (final KeyboardShortcutStateMachine keyboard : mKeyboards.values()) {
            cancel |= keyboard.reset();
        }
        mKeyboards.clear();
        if (cancel) cancelSelections();
    }

    private static void cancelSelections() {
        DesktopOperations.cancelAltTab();
        DisplaySwitchController.cancel();
    }

    private void refreshRouting() {
        final int displayId = sTargetDisplay;
        final int generation = ++mDeviceGeneration;
        if (displayId < 0) {
            mRoutedKeyboards = Set.of();
            return;
        }
        // InputManagerGlobal publishes generation changes only for materialized
        // devices. Re-read after each callback so later route commits notify us.
        for (final int id : InputDevice.getDeviceIds()) InputDevice.getDevice(id);
        // Device-generation callbacks also arrive after InputReader commits an
        // association. An unconfirmed device remains Android's, not our shortcut source.
        DesktopOperations.executeSerialized(() -> {
            final Set<Integer> ids = new HashSet<>();
            try {
                for (final int id : ShellAccess.routedKeyboardDeviceIds(displayId)) ids.add(id);
            } catch (IOException error) {
                CompatibilityDiagnostics.record("INPUT-SHORTCUTS-001",
                        "Could not observe shortcut keyboard routing", error.getMessage(), error);
            }
            MAIN.post(() -> {
                if (sInstance == this && sTargetDisplay == displayId
                        && mDeviceGeneration == generation) {
                    mRoutedKeyboards = Set.copyOf(ids);
                    mHostedKeyboards.forEach((id, hosted) -> { if (!ids.contains(id)) hosted.cancel(); });
                }
            });
        });
    }
}
