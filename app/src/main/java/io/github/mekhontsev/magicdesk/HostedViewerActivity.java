package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.res.Configuration;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

/**
 * System bars belong to the Android window, not its current X11 or Wayland client.
 *
 * <p>Android moves the tasks of a removed display onto the default display. A whole-desktop
 * viewer whose desktop still shows on another display ends with its output instead: it detaches,
 * and the session keeps running there. A desktop that shows nowhere else follows its viewer to
 * the default display, as a computer's desktop returns to its own screen when a monitor is
 * unplugged, if its viewer {@linkplain #followsToDefaultDisplay follows}.
 */
abstract class HostedViewerActivity extends Activity implements HostedWindowPresentation.ContentHost {
    private HostedUiScale.Area area;
    private int areaDisplayId;
    private boolean clientFullscreen, hidden, imeVisible, edgeToEdge, started;
    private int restoreBars, restoreBehavior;
    private int output = Display.INVALID_DISPLAY;
    private DisplayManager displays;
    private final DisplayManager.DisplayListener outputListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) { }
        @Override public void onDisplayChanged(int displayId) {
            Display display = getDisplay();
            if (display == null || display.getDisplayId() != displayId) return;
            area = null;
            outputChanged();
        }
        @Override public void onDisplayRemoved(int displayId) {
            if (displayId != output || displayId == Display.DEFAULT_DISPLAY) return;
            output = Display.INVALID_DISPLAY;
            if (!wholeDesktopViewer() || isFinishing() || isDestroyed()) return;
            if (followsToDefaultDisplay(displayId)) trackOutput();
            else detachHostedWindow();
        }
    };

    private InputManager inputs;
    private final InputManager.InputDeviceListener keyboardListener = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int deviceId) { applySoftInputState(); }
        @Override public void onInputDeviceRemoved(int deviceId) { applySoftInputState(); }
        @Override public void onInputDeviceChanged(int deviceId) { applySoftInputState(); }
    };

    public abstract boolean wholeDesktopViewer();

    /** Null until this viewer is attached to a session. */
    protected abstract HostedWindowPresentation viewerPresentation();

    public final boolean viewerVisible() { return started && wholeDesktopViewer(); }

    private void viewerChanged() {
        HostedWindowPresentation presentation = viewerPresentation();
        if (presentation != null) presentation.viewerChanged();
    }

    /** The display that shows this viewer changed its mode or state. */
    protected void outputChanged() { }

    // Presentation, layout and the protocol binding consume the same snapshot. A catalog
    // change or focus handoff does not need another WindowManager insets query.
    static HostedUiScale.Area displayArea(Activity activity) {
        if (!(activity instanceof HostedViewerActivity viewer)) return HostedUiScale.measure(activity);
        Display display = viewer.getDisplay();
        int id = display == null ? Display.DEFAULT_DISPLAY : display.getDisplayId();
        if (viewer.area == null || viewer.areaDisplayId != id) {
            viewer.area = HostedUiScale.measure(viewer);
            viewer.areaDisplayId = id;
        }
        return viewer.area;
    }

    /**
     * Whether this whole-desktop viewer stays open when {@code removedDisplay}, its display, is
     * removed, and moves with its task to the default display.
     */
    protected boolean followsToDefaultDisplay(int removedDisplay) { return false; }

    /** Ends this viewer without closing its client or session. */
    public abstract void detachHostedWindow();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        displays = getSystemService(DisplayManager.class);
        if (displays != null) displays.registerDisplayListener(outputListener, new Handler(Looper.getMainLooper()));
        trackOutput();
        inputs = getSystemService(InputManager.class);
        if (inputs != null) inputs.registerInputDeviceListener(keyboardListener, new Handler(Looper.getMainLooper()));
        applySoftInputState();
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        viewerChanged();
    }

    @Override protected void onStop() {
        started = false;
        viewerChanged();
        super.onStop();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        viewerChanged();
    }

    @Override protected void onDestroy() {
        if (displays != null) displays.unregisterDisplayListener(outputListener);
        if (inputs != null) inputs.unregisterInputDeviceListener(keyboardListener);
        super.onDestroy();
    }

    /**
     * Follows a move the user made, but not Android's evacuation of a removed output:
     * the removal callback can arrive after the configuration change that moved this window.
     */
    private void trackOutput() {
        Display display = getDisplay();
        if (display == null || display.getDisplayId() == output) return;
        if (output != Display.INVALID_DISPLAY && displays != null && displays.getDisplay(output) == null) return;
        output = display.getDisplayId();
    }

    /** Focus does not show the IME beside a physical keyboard; an explicit request still does. */
    private void applySoftInputState() {
        int current = getWindow().getAttributes().softInputMode;
        int next = PhysicalKeyboardSoftInput.softInputMode(current, PhysicalKeyboardSoftInput.connected());
        if (next != current) getWindow().setSoftInputMode(next);
    }

    final void installViewerInsets(View root) {
        SystemBarInsets.addToPadding(root, true, this, this::applyViewerInsets);
    }

    final void clientFullscreen(boolean requested) {
        if (clientFullscreen == requested) return;
        clientFullscreen = requested;
        View decor = getWindow().getDecorView();
        WindowInsets insets = decor.getRootWindowInsets();
        if (insets != null) applyViewerInsets(insets);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        area = null;
        super.onConfigurationChanged(configuration);
        trackOutput();
        getWindow().getDecorView().requestApplyInsets();
    }

    /**
     * A whole desktop fills the phone, and any other display that no MagicDesk Desktop hosts:
     * there the viewer is the display's only content, and an extended Linux desktop's monitor
     * must not lose a band to the external display's caption or bars.
     */
    private static boolean ownsDisplay(int displayId) {
        return displayId == Display.DEFAULT_DISPLAY || !DesktopRuntimeBridge.hasWorkspace(displayId);
    }

    private boolean applyViewerInsets(WindowInsets insets) {
        Display display = getDisplay();
        boolean whole = wholeDesktopViewer() && !isInMultiWindowMode()
                && display != null && ownsDisplay(display.getDisplayId());
        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars == null) return false;
        if (edgeToEdge != whole) {
            edgeToEdge = whole;
            getWindow().setDecorFitsSystemWindows(!whole);
        }
        boolean ime = insets.isVisible(WindowInsets.Type.ime());
        boolean hide = whole || clientFullscreen;
        if (hide && !hidden) {
            restoreBehavior = bars.getSystemBarsBehavior();
            restoreBars = 0;
            if (insets.isVisible(WindowInsets.Type.statusBars())) restoreBars |= WindowInsets.Type.statusBars();
            if (insets.isVisible(WindowInsets.Type.navigationBars())) restoreBars |= WindowInsets.Type.navigationBars();
            if (insets.isVisible(WindowInsets.Type.captionBar())) restoreBars |= WindowInsets.Type.captionBar();
            bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            bars.hide(WindowInsets.Type.systemBars());
        } else if (!hide && hidden) {
            bars.setSystemBarsBehavior(restoreBehavior);
            if (restoreBars != 0) bars.show(restoreBars);
        } else if (whole && imeVisible && !ime && insets.isVisible(WindowInsets.Type.navigationBars())) {
            // Closing the IME may leave navigation visible. A user's transient swipe is not an IME exit.
            bars.hide(WindowInsets.Type.navigationBars());
        }
        hidden = hide;
        imeVisible = ime;
        return whole;
    }
}
