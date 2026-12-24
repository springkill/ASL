package io.github.mekhontsev.magicdesk;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.util.Log;
import android.view.Display;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Applies the user's {@link DisplayConnectionLayout} as an external display connects:
 * Desktop or a full-screen Linux desktop on the new display, on the built-in display,
 * or on both.
 *
 * <p>Only an arrival is a request. A display that was connected before the runtime
 * or the setting started, a Desktop the user closed, and a display that merely
 * changes never start one. Wired, wireless and overlay (simulated secondary)
 * outputs qualify; displays MagicDesk created for itself and other applications'
 * virtual displays do not. The whole layout yields to a self-test. A Desktop start uses the
 * Control Panel's transition and yields to one already in progress; a Linux desktop uses the
 * shared graphics launch and needs neither Desktop nor HOME. A locked phone defers the whole
 * layout until the user unlocks it, because Desktop takes HOME on the new display.
 */
final class ExternalDisplayDesktopAutoStart {
    private static final String TAG = "MagicDeskDisplayAutoStart";

    private final Context mContext;
    private final Handler mHandler;
    // Handler thread only.
    private final Set<Integer> mAwaitingUnlock = new LinkedHashSet<>();
    private BroadcastReceiver mUnlockReceiver;
    private volatile boolean mDestroyed;

    ExternalDisplayDesktopAutoStart(final Context context, final Handler handler) {
        mContext = context;
        mHandler = handler;
    }

    /** Handler thread. The catalog and settings are read on the task command queue. */
    void onDisplayAdded(final int displayId) {
        if (mDestroyed || displayId <= Display.DEFAULT_DISPLAY) return;
        TaskCommandQueue.execute(() -> evaluate(displayId));
    }

    /** Handler thread. */
    void onDisplayRemoved(final int displayId) {
        if (mAwaitingUnlock.remove(displayId) && mAwaitingUnlock.isEmpty()) unregisterUnlockReceiver();
    }

    /** Handler thread. */
    void destroy() {
        mDestroyed = true;
        mAwaitingUnlock.clear();
        unregisterUnlockReceiver();
    }

    /** Whether a connected display is an output the user attached, not one an application created. */
    static boolean qualifies(final DesktopDisplayInfo display) {
        if (display == null || display.owned || !display.canHostDesktop || display.isDefaultDisplay()) {
            return false;
        }
        return switch (display.source) {
            case "wired", "wireless", "overlay" -> true;
            default -> false;
        };
    }

    private void evaluate(final int displayId) {
        if (mDestroyed) return;
        final DisplayConnectionLayout layout = MagicDeskSettings.load().displayConnection;
        if (!layout.active()) return;
        final DesktopDisplayInfo[] displays;
        try {
            displays = DesktopDisplayCatalog.read();
        } catch (IOException | RuntimeException error) {
            report(displayId, false, "display catalog unavailable: " + ShellAccess.usefulMessage(error));
            return;
        }
        if (!qualifies(find(displays, displayId))) return;
        // A self-test attaches its own simulated display. The user's layout must not start there.
        if (DesktopSelfTestRunState.isActive()) {
            report(displayId, false, "a self-test is running");
            return;
        }
        final KeyguardManager keyguard = mContext.getSystemService(KeyguardManager.class);
        if (keyguard != null && keyguard.isKeyguardLocked()) {
            report(displayId, true, "waiting for unlock");
            mHandler.post(() -> awaitUnlock(displayId));
            return;
        }
        if (layout.spansLinux()) {
            startExtended(layout, displayId);
            return;
        }
        runSteps(layout, layout.steps(displayId), 0, displays);
    }

    /**
     * Task command queue. One Linux desktop across the arriving display (its primary monitor)
     * and the built-in display: one X11 screen spanning both, or one Wayland output on each. The pointer crosses between them only while display input is
     * routed, so the extended desktop selects input on its primary display, as Desktop does
     * after preparation.
     */
    private void startExtended(final DisplayConnectionLayout layout, final int displayId) {
        Log.i(TAG, "extending the Linux desktop across displays " + displayId + " and 0");
        final Consumer<Throwable> done = error -> {
            final String detail = error == null ? "Linux desktop extended" : ShellAccess.usefulMessage(error);
            report(displayId, error == null, detail);
            if (error != null) {
                CompatibilityDiagnostics.record("DISPLAY-AUTOSTART-003",
                        "Could not extend the Linux desktop across the displays", detail);
                return;
            }
            if (mDestroyed || !ShellAccess.isReady()) return;
            MagicDeskRuntime.selectInputDisplay(displayId, result -> {
                if (!result.success) report(displayId, false, "input stays unrouted: " + result.message);
            });
        };
        final GraphicalProtocol protocol;
        try {
            final DesktopEntry entry = DesktopEntrySource.GUEST.read(mContext, layout.linuxEntry());
            protocol = entry instanceof DesktopApplicationShortcut shortcut && shortcut.graphics != null
                    ? shortcut.graphics.protocol() : GraphicalProtocol.X11;
        } catch (IOException | RuntimeException error) {
            mHandler.post(() -> done.accept(error));
            return;
        }
        final List<Integer> displays = List.of(displayId, Display.DEFAULT_DISPLAY);
        if (protocol == GraphicalProtocol.WAYLAND) {
            WaylandExtendedDesktop.start(mContext, layout.linuxEntry(), displays, done);
        } else {
            X11ExtendedDesktop.start(mContext, layout.linuxEntry(), displays, done);
        }
    }

    /**
     * Task command queue. Starts one display at a time: a Desktop start is one transition,
     * and the next display waits for its result. A failed step does not cancel the rest.
     */
    private void runSteps(final DisplayConnectionLayout layout, final List<DisplayConnectionLayout.Step> steps,
            final int index, final DesktopDisplayInfo[] displays) {
        // The user may have stopped MagicDesk while the previous step ran.
        if (mDestroyed || index >= steps.size()) return;
        final DisplayConnectionLayout.Step step = steps.get(index);
        final Runnable next = () -> TaskCommandQueue.execute(() -> runSteps(layout, steps, index + 1, displays));
        if (step.role() == DisplayConnectionLayout.Role.LINUX) {
            Log.i(TAG, "starting the Linux desktop on display " + step.displayId());
            LinuxDesktopDisplayLaunch.start(mContext, layout.linuxEntry(), step.displayId(), error -> {
                final String detail = error == null ? "Linux desktop started" : ShellAccess.usefulMessage(error);
                report(step.displayId(), error == null, detail);
                if (error != null) {
                    CompatibilityDiagnostics.record("DISPLAY-AUTOSTART-002",
                            "Could not start the Linux desktop on a display", detail);
                }
                next.run();
            });
            return;
        }
        final String refused = refuseDesktop(find(displays, step.displayId()));
        if (refused != null) {
            report(step.displayId(), false, refused);
            next.run();
            return;
        }
        if (mDestroyed) return;
        Log.i(TAG, "starting Desktop on display " + step.displayId());
        DesktopOperations.showDesktop(find(displays, step.displayId()), result -> {
            report(step.displayId(), result.success, result.success ? "desktop started" : result.message);
            if (!result.success) {
                CompatibilityDiagnostics.record("DISPLAY-AUTOSTART-001",
                        "Could not start Desktop on the connected display", result.message);
            }
            next.run();
        });
    }

    /** Why Desktop may not start on {@code display} now, or null after admitting the start. */
    private String refuseDesktop(final DesktopDisplayInfo display) {
        if (!RuntimeCapabilities.allowsDesktop(Build.VERSION.SDK_INT)) return "Desktop requires Android 15";
        if (!ShellAccess.isReady()) return "Desktop requires the privileged service";
        if (display == null || !display.canHostDesktop) return "the display cannot host Desktop";
        final String blocked = DesktopStartAdmission.blocked();
        if (blocked != null) return blocked;
        if (!DesktopStartAdmission.authorize(mContext)) return "device setup is incomplete; open MagicDesk to finish it";
        return null;
    }

    private static DesktopDisplayInfo find(final DesktopDisplayInfo[] displays, final int displayId) {
        for (final DesktopDisplayInfo display : displays) {
            if (display.id == displayId) return display;
        }
        return null;
    }

    private void awaitUnlock(final int displayId) {
        if (mDestroyed) return;
        mAwaitingUnlock.add(displayId);
        if (mUnlockReceiver == null) {
            // EVENT_WAIT: ACTION_USER_PRESENT; unbounded, ended by unlock, the display's removal
            // or the runtime's shutdown. Nothing blocks while it is pending.
            mUnlockReceiver = new BroadcastReceiver() {
                @Override public void onReceive(final Context context, final Intent intent) {
                    resumeAfterUnlock();
                }
            };
            mContext.registerReceiver(mUnlockReceiver, new IntentFilter(Intent.ACTION_USER_PRESENT), null, mHandler);
        }
        // An unlock between the queue's check and this registration sent its broadcast already.
        final KeyguardManager keyguard = mContext.getSystemService(KeyguardManager.class);
        if (keyguard == null || !keyguard.isKeyguardLocked()) resumeAfterUnlock();
    }

    private void resumeAfterUnlock() {
        final List<Integer> displays = List.copyOf(mAwaitingUnlock);
        mAwaitingUnlock.clear();
        unregisterUnlockReceiver();
        // Re-evaluated as an arrival: the setting, display and gates may have changed.
        for (final int id : displays) onDisplayAdded(id);
    }

    private void unregisterUnlockReceiver() {
        if (mUnlockReceiver == null) return;
        mContext.unregisterReceiver(mUnlockReceiver);
        mUnlockReceiver = null;
    }

    private static void report(final int displayId, final boolean success, final String detail) {
        Log.i(TAG, "display " + displayId + ": " + detail);
        try {
            DesktopAutomationEventJournal.record("display", "autoStart", success,
                    "display=" + displayId + " " + detail,
                    new org.json.JSONObject().put("displayId", displayId).put("detail", detail));
        } catch (org.json.JSONException ignored) {
            DesktopAutomationEventJournal.record("display", "autoStart", success,
                    "display=" + displayId + " " + detail);
        }
    }
}
