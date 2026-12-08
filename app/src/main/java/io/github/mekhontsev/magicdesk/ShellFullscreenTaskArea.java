package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Coordinates stable per-task fullscreen planes on one desktop. */
final class ShellFullscreenTaskArea implements AutoCloseable {
    interface FullscreenTaskStarter {
        int start(Object taskAreaToken) throws ReflectiveOperationException;
    }

    /** How a task that Android takes out of fullscreen leaves its plane as a window. */
    interface WindowExit {
        /**
         * Shows the task, still in its plane, as a window at window {@code bounds}, leaving the
         * plane in the same transition, as a window that Desktop frames does. False leaves the
         * task to its plane, which shows it as a freeform window at {@code bounds}.
         */
        boolean show(int displayId, int taskId, Rect bounds);
    }

    enum FocusResult {
        NOT_HANDLED,
        DESKTOP_FOREGROUND,
        WORKSPACE_FOREGROUND,
        FULLSCREEN_FOREGROUND
    }

    enum CloseResult {
        NOT_HANDLED,
        SUCCEEDED,
        FAILED
    }

    private static final String TAG = "MagicDeskFullscreenTopology";
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_FREEFORM = 5;

    private final ShellDesktopTaskOwnership mOwnership;
    private final ShellFullscreenTaskPlanes mPlanes;
    private final WindowExit mWindowExit;
    private final Map<Integer, Rect> mAppRestoreBounds = new HashMap<>();

    private int mDisplayId = -1;

    ShellFullscreenTaskArea(
            final ShellDesktopTaskOwnership ownership,
            final ShellDesktopSurfaceOrder surfaceOrder,
            final WindowExit windowExit) {
        if (ownership == null || windowExit == null) {
            throw new IllegalArgumentException(
                    "desktop task ownership and window exit are required");
        }
        mOwnership = ownership;
        mPlanes = new ShellFullscreenTaskPlanes(surfaceOrder);
        mWindowExit = windowExit;
    }

    synchronized ShellFullscreenTaskArea.FocusResult focusStack(
            final Object service,
            final int displayId,
            final int[] taskIds) throws ReflectiveOperationException {
        if (displayId != mDisplayId) {
            return ShellFullscreenTaskArea.FocusResult.NOT_HANDLED;
        }
        if (taskIds == null || taskIds.length == 0) {
            return ShellFullscreenTaskArea.FocusResult.NOT_HANDLED;
        }
        final int targetTaskId = taskIds[taskIds.length - 1];
        final Object targetTask = HiddenTaskApi.requireTask(
                service, displayId, targetTaskId);
        if (!mOwnership.isDesktopHostTask(targetTaskId)
                && !mOwnership.isDesktopTask(targetTask)) {
            return ShellFullscreenTaskArea.FocusResult.NOT_HANDLED;
        }
        final int[] desktopTaskIds = desktopFocusTasks(
                service, displayId, taskIds);
        if (desktopTaskIds.length == 0) {
            return ShellFullscreenTaskArea.FocusResult.NOT_HANDLED;
        }
        // Once the owner attempts execution, failure cannot authorize raw focus.
        return mPlanes.focusStack(
                service, displayId, desktopTaskIds, mOwnership);
    }

    ShellActivityStartController.Listener launchGuard() {
        return mPlanes.launchGuard();
    }

    void prepareLaunch(Object service, int displayId) throws ReflectiveOperationException {
        mPlanes.prepareLaunch(service, displayId);
    }

    synchronized boolean ownsFocusTarget(
            final Object service,
            final int displayId,
            final int taskId) throws ReflectiveOperationException {
        if (displayId != mDisplayId || taskId < 0) {
            return false;
        }
        final Object task = HiddenTaskApi.requireTask(
                service, displayId, taskId);
        return mOwnership.isDesktopHostTask(taskId)
                || mOwnership.isDesktopTask(task);
    }

    synchronized boolean concealForShowDesktop(final int displayId) {
        return mPlanes.concealForShowDesktop(displayId);
    }

    synchronized boolean beginAppFullscreen(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect restoreBounds,
            final boolean refreshCaption,
            final int densityDpi) {
        if (displayId != mDisplayId || restoreBounds == null
                || restoreBounds.isEmpty()) {
            return false;
        }
        final boolean entered = mPlanes.beginFullscreen(
                service,
                displayId,
                taskId,
                refreshCaption,
                densityDpi,
                mOwnership);
        if (entered) {
            mAppRestoreBounds.put(
                    Integer.valueOf(taskId), new Rect(restoreBounds));
        }
        return entered;
    }

    synchronized boolean beginFullscreen(
            final Object service,
            final int displayId,
            final int taskId,
            final boolean refreshCaption,
            final int densityDpi) {
        return displayId == mDisplayId
                && mPlanes.beginFullscreen(
                        service,
                        displayId,
                        taskId,
                        refreshCaption,
                        densityDpi,
                        mOwnership);
    }

    synchronized int launchFullscreen(
            final Object service,
            final int displayId,
            final FullscreenTaskStarter starter,
            final int densityDpi)
            throws ReflectiveOperationException {
        if (displayId != mDisplayId) {
            throw new IllegalArgumentException(
                    "display is not configured: " + displayId);
        }
        return mPlanes.launchFullscreen(
                service, displayId, starter, densityDpi, mOwnership);
    }

    synchronized void releaseToAndroid(final Object service, final int displayId, final int[] taskIds)
            throws ReflectiveOperationException {
        mPlanes.releaseToAndroid(service, displayId, taskIds);
        for (final int taskId : taskIds) { mAppRestoreBounds.remove(taskId); }
    }

    synchronized boolean ownsFullscreenTask(final int taskId) { return mPlanes.ownsTask(taskId); }

    /**
     * Returns a desktop task to a window: freeform, or MULTI_WINDOW for a captionless maximized
     * window. The same owner serves fullscreen exits and windows changing presentation in place.
     * A task leaving its plane enters {@code targetParentToken}, such as the content root of its
     * hidden window root, in the same transition; a task in no plane makes no such move and fails.
     */
    synchronized boolean restoreTask(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi,
            final int windowingMode,
            final Object targetParentToken) {
        if (displayId != mDisplayId) {
            return false;
        }
        final Integer taskKey = Integer.valueOf(taskId);
        final Rect appBounds = mAppRestoreBounds.get(taskKey);
        final Rect restoreBounds = bounds == null ? appBounds : bounds;
        if (restoreBounds == null || restoreBounds.isEmpty()) {
            return false;
        }
        try {
            final Object task = HiddenTaskApi.requireTask(
                    service, displayId, taskId);
            if (!mOwnership.isDesktopTask(task)) {
                return false;
            }
            if (mPlanes.ownsTask(taskId)) {
                if (!mPlanes.restoreWindow(service, displayId, taskId,
                        restoreBounds, densityDpi, windowingMode, targetParentToken)) {
                    return false;
                }
            } else if (targetParentToken != null) {
                return false;
            } else {
                // Native caption controls can enter fullscreen without a
                // MagicDesk plane, and a window changes presentation without
                // one. Apply in place; there is no owned parent to detach or
                // release, and no reason to create one first.
                ShellPreparedTaskTransition.applyWindow(service, displayId,
                        taskId, restoreBounds, densityDpi, windowingMode);
                TaskDisplayAreaLaunchCommand.waitForTaskWindowBounds(
                        service, displayId, taskId, windowingMode, restoreBounds);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not restore desktop task=" + taskId, error);
            return false;
        }
        mAppRestoreBounds.remove(taskKey);
        return true;
    }

    synchronized ShellFullscreenTaskArea.CloseResult closeTask(
            final Object service,
            final int displayId,
            final int taskId,
            final int focusTaskId) {
        if (displayId != mDisplayId || !mPlanes.ownsTask(taskId)) {
            return ShellFullscreenTaskArea.CloseResult.NOT_HANDLED;
        }
        final boolean closed = mPlanes.closeTask(
                service, displayId, taskId, focusTaskId, mOwnership);
        if (closed) {
            mAppRestoreBounds.remove(Integer.valueOf(taskId));
        }
        return closed
                ? ShellFullscreenTaskArea.CloseResult.SUCCEEDED
                : ShellFullscreenTaskArea.CloseResult.FAILED;
    }

    synchronized boolean onWindowingModeChanged(
            final Object service,
            final int displayId,
            final int taskId,
            final int windowingMode,
            final boolean focused,
            final java.util.List<FrameworkTaskSnapshot> previousTasks) {
        if (displayId != mDisplayId) {
            return false;
        }
        if (windowingMode == WINDOWING_MODE_FULLSCREEN) {
            mPlanes.adoptFullscreenTask(service, displayId, taskId, mOwnership, previousTasks);
        }
        final Integer taskKey = Integer.valueOf(taskId);
        final boolean released =
                !focused
                        && windowingMode != WINDOWING_MODE_FULLSCREEN
                        && mAppRestoreBounds.containsKey(taskKey);
        // Android took a task in a plane out of fullscreen: the window it asked for is where the
        // task now is. A freeform task becomes the window Desktop shows; any other leaves its
        // plane as a freeform window.
        final Rect window = mPlanes.leftFullscreenBounds(service, displayId, taskId, windowingMode);
        if (window != null && !(windowingMode == WINDOWING_MODE_FREEFORM
                && mWindowExit.show(displayId, taskId, window))) {
            mPlanes.restoreWindow(service, displayId, taskId, window,
                    DesktopTaskDensity.UNCHANGED, WINDOWING_MODE_FREEFORM, null);
        }
        if (released) {
            mAppRestoreBounds.remove(taskKey);
            Log.i(TAG, "released background app fullscreen task=" + taskId
                    + " display=" + displayId);
        }
        return released;
    }

    synchronized void onTaskRemovalStarted(
            final Object service,
            final int taskId) {
        mPlanes.onTaskRemovalStarted(service, taskId, mOwnership);
    }

    synchronized boolean recoverAnchorFocus(
            final Object service,
            final int taskId) {
        return mPlanes.recoverAnchorFocus(service, taskId, mOwnership);
    }

    synchronized void onTaskRemoved(final int taskId) {
        mPlanes.onTaskRemoved(taskId);
        mAppRestoreBounds.remove(Integer.valueOf(taskId));
    }

    synchronized void addDensityOperation(
            final FrameworkWindowingApi windowing,
            final Object transaction,
            final int taskId,
            final int densityDpi) throws ReflectiveOperationException {
        mPlanes.addDensityOperation(
                windowing, transaction, taskId, densityDpi);
    }

    synchronized void onTaskDisplayChanged(
            final int taskId,
            final int displayId) {
        if (displayId == mDisplayId) {
            return;
        }
        mPlanes.onTaskDisplayChanged(taskId, displayId);
        mAppRestoreBounds.remove(Integer.valueOf(taskId));
    }

    synchronized void configure(final int displayId) {
        if (displayId < 0) {
            close();
            return;
        }
        if (mDisplayId != displayId) {
            close();
        }
        mDisplayId = displayId;
        mPlanes.configure(displayId);
    }

    int[] desktopFocusTasks(
            final Object service,
            final int displayId,
            final int[] taskIds) throws ReflectiveOperationException {
        final List<Integer> output = new ArrayList<>();
        for (final int taskId : taskIds) {
            final Object task = HiddenTaskApi.requireTask(
                    service, displayId, taskId);
            if (mOwnership.isDesktopHostTask(taskId)
                    || mOwnership.isDesktopTask(task)) {
                output.add(Integer.valueOf(taskId));
            }
        }
        final int[] result = new int[output.size()];
        for (int index = 0; index < output.size(); index++) {
            result[index] = output.get(index).intValue();
        }
        // HOME partitions an explicit workspace plan. Injecting it here would
        // turn a single-task activation into replacement of its background.
        return result;
    }

    @Override
    public synchronized void close() {
        mPlanes.configure(-1);
        mAppRestoreBounds.clear();
        mDisplayId = -1;
    }
}
