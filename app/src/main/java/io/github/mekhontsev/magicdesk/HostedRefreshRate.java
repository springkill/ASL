package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.WindowManager;

/** Android display-mode policy for hosted Linux screens. */
final class HostedRefreshRate {
    private HostedRefreshRate() {}

    /** Rate of the mode currently driving the activity's display, rounded to whole hertz. */
    static int current(Activity activity) {
        final Display display = activity.getDisplay();
        return display == null ? 0 : Math.round(display.getRefreshRate());
    }

    /** Requests the fastest mode at the display's current resolution; the system may still limit it. */
    static void preferFastest(Activity activity) {
        final Display display = activity.getDisplay();
        if (display == null) return;
        final Display.Mode mode = fastest(display.getMode(), display.getSupportedModes());
        final WindowManager.LayoutParams attributes = activity.getWindow().getAttributes();
        if (mode == null || attributes.preferredDisplayModeId == mode.getModeId()) return;
        attributes.preferredDisplayModeId = mode.getModeId();
        activity.getWindow().setAttributes(attributes);
    }

    /** Reports mode changes of the activity's display on the main thread until the returned action runs. */
    static Runnable observe(Activity activity, Runnable changed) {
        final DisplayManager displays = activity.getSystemService(DisplayManager.class);
        final DisplayManager.DisplayListener listener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int id) {}
            @Override public void onDisplayRemoved(int id) {}
            @Override public void onDisplayChanged(int id) {
                final Display display = activity.getDisplay();
                if (display != null && display.getDisplayId() == id) changed.run();
            }
        };
        displays.registerDisplayListener(listener, new Handler(Looper.getMainLooper()));
        return () -> displays.unregisterDisplayListener(listener);
    }

    static Display.Mode fastest(Display.Mode current, Display.Mode[] modes) {
        if (current == null || modes == null) return null;
        Display.Mode best = current;
        for (Display.Mode mode : modes) {
            if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                    && mode.getPhysicalHeight() == current.getPhysicalHeight()
                    && mode.getRefreshRate() > best.getRefreshRate()) best = mode;
        }
        return best;
    }
}
