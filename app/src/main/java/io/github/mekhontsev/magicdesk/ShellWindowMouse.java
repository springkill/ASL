package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import java.io.IOException;

/** Shell process inputs of {@link WindowMouseGuard}: associations, inventory and change events. */
final class ShellWindowMouse implements WindowMouseGuard.Host,
        DisplayManager.DisplayListener, InputManager.InputDeviceListener {
    private static final String JOURNAL = "window-mouse-routing.json";
    private final DisplayManager mDisplays;
    private final InputManager mInputs;
    private final FrameworkInputRoutingApi mApi;
    private WindowMouseGuard mGuard;

    private ShellWindowMouse(final Context context) throws ReflectiveOperationException {
        mDisplays = context.getSystemService(DisplayManager.class);
        mInputs = context.getSystemService(InputManager.class);
        mApi = FrameworkRuntime.current().inputRouting();
    }

    /** Null when Android chooses the pointer's display itself: one global pointer, or a system topology. */
    static WindowMouseGuard create(final Context context) {
        if (FrameworkInputRoutingApi.usesGlobalPointerRouting(Build.VERSION.SDK_INT)) return null;
        try {
            final var host = new ShellWindowMouse(ShellIdentityContext.create(context));
            if (host.mDisplays == null || host.mInputs == null || host.mApi.hasDisplayTopology()) return null;
            host.mGuard = new WindowMouseGuard(host, new DesktopInputRoutingOwnership(JOURNAL));
            return host.mGuard;
        } catch (ReflectiveOperationException | RuntimeException
                | android.content.pm.PackageManager.NameNotFoundException error) {
            Log.w("MagicDeskDisplays", "Mouse placement beside Linux windows is unavailable", error);
            return null;
        }
    }

    @Override public String displayUniqueId(final int displayId) throws IOException {
        if (!ordinary(displayId)) throw new IOException("not a mouse display: " + displayId);
        return mApi.displayUniqueId(displayId);
    }

    private boolean ordinary(final int displayId) {
        final Display display = mDisplays.getDisplay(displayId);
        return display != null && (display.getFlags() & Display.FLAG_PRIVATE) == 0;
    }

    @Override public boolean present(final String uniqueId) {
        for (final Display display : mDisplays.getDisplays()) {
            try { if (uniqueId.equals(mApi.displayUniqueId(display.getDisplayId()))) return true; }
            catch (IOException ignored) { /* Removed since the list was read. */ }
        }
        return false;
    }

    @Override public String inventory() throws IOException {
        try { return FrameworkInputSnapshotSource.readLocal(); }
        catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("input inventory interrupted", error);
        }
    }

    @Override public FrameworkInputRoutingSnapshot snapshot() throws IOException { return mApi.snapshot(); }
    @Override public void setUniqueId(final String port, final String uniqueId) throws IOException { mApi.setUniqueId(port, uniqueId); }
    @Override public void setDisplayPort(final String port, final Integer display) throws IOException { mApi.setDisplayPort(port, display); }

    @Override public void observe(final boolean enabled) {
        if (enabled) {
            final Handler handler = new Handler(Looper.getMainLooper());
            mDisplays.registerDisplayListener(this, handler);
            mInputs.registerInputDeviceListener(this, handler);
        } else {
            mDisplays.unregisterDisplayListener(this);
            mInputs.unregisterInputDeviceListener(this);
        }
    }

    @Override public void failed(final IOException error) {
        Log.w("MagicDeskDisplays", "Cannot keep the mouse beside a Linux window", error);
    }

    @Override public void onDisplayAdded(final int displayId) {
        // Private displays, ours among them, are what the guard protects from.
        if (ordinary(displayId)) mGuard.ordinaryDisplayAdded();
    }
    @Override public void onDisplayRemoved(final int displayId) { mGuard.displayRemoved(); }
    @Override public void onDisplayChanged(final int displayId) { }
    @Override public void onInputDeviceAdded(final int deviceId) { mGuard.mouseAdded(); }
    @Override public void onInputDeviceRemoved(final int deviceId) { }
    @Override public void onInputDeviceChanged(final int deviceId) { }
}
