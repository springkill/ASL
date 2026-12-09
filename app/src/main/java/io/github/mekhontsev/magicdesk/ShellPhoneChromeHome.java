package io.github.mekhontsev.magicdesk;

import android.os.RemoteException;
import android.util.Log;
import android.view.Display;

/** Routes an OEM Home key only after Android identifies the destination task. */
final class ShellPhoneChromeHome {
    private final Object service;
    private final IActivityLaunchCallback launcher;
    private final java.util.function.IntSupplier chromeArea;
    private volatile boolean enabled;
    private volatile int contained = -1;
    /** The task whose flags hold the containment: the HOME leaf itself or its root HOME task. */
    private volatile int containedRoot = -1;
    private volatile int lastVisible = -1;

    ShellPhoneChromeHome(Object service, IActivityLaunchCallback launcher,
            java.util.function.IntSupplier chromeArea) {
        this.service = service;
        this.launcher = launcher;
        this.chromeArea = chromeArea;
    }

    synchronized void configure(boolean active) {
        enabled = active;
        if (!active) {
            lastVisible = -1;
            restore();
        }
    }

    static boolean matches(int feature, int area, int display, int type, int user,
            String component, String top) {
        return feature > TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId()
                && area == feature && display == Display.DEFAULT_DISPLAY && user >= 0
                && type == FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME && !component.isEmpty()
                && component.equals(top) && !component.startsWith(BuildConfig.APPLICATION_ID + "/");
    }

    /** The firmware launcher of the phone in its ordinary task area, started by the Home key. */
    static boolean restartsPhoneLauncher(int feature, int display, int type, int user,
            String component, String top) {
        return feature == TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId()
                && display == Display.DEFAULT_DISPLAY && user >= 0
                && type == FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME && !component.isEmpty()
                && component.equals(top) && !component.startsWith(BuildConfig.APPLICATION_ID + "/");
    }

    void onFront(android.app.ActivityManager.RunningTaskInfo info) {
        if (!enabled || info == null) return;
        try {
            if (HiddenTaskApi.getTaskActivityType(info) != FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME) return;
            final int area = chromeArea.getAsInt();
            if (area < 0 || HiddenTaskApi.getTaskDisplayAreaFeatureId(info) != area) return;
            final FrameworkTaskSnapshot task = FrameworkTaskSnapshotSource.findTask(
                    service, Display.DEFAULT_DISPLAY, info.taskId);
            if (task != null) route(area, task);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w("MagicDeskChromeHost", "cannot inspect phone HOME", error);
        }
    }

    /**
     * A repeated Home key restarts the launcher that is already running. In the chrome area the
     * contained task is routed again; in the phone's ordinary area the active lease presents the
     * Desktop. Recents gestures do not restart an activity and remain with the firmware.
     */
    void onRestart(android.app.ActivityManager.RunningTaskInfo info) {
        if (!enabled || info == null) return;
        try {
            if (HiddenTaskApi.getTaskActivityType(info) != FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME) return;
            final int area = chromeArea.getAsInt();
            if (area < 0) return;
            final FrameworkTaskSnapshot task = FrameworkTaskSnapshotSource.findTask(
                    service, Display.DEFAULT_DISPLAY, info.taskId);
            if (task == null) return;
            if (task.displayAreaFeatureId == area) {
                route(area, task);
            } else if (restartsPhoneLauncher(task.displayAreaFeatureId, task.displayId,
                    task.activityType, task.userId, task.componentName, task.topActivityName)) {
                // No shell lock across the call into the owner of the active role lease.
                launcher.presentPhoneHomeForLauncher(task.userId, task.componentName);
            }
        } catch (ReflectiveOperationException | RemoteException | RuntimeException error) {
            Log.w("MagicDeskChromeHost", "cannot route restarted phone HOME", error);
        }
    }

    void observe(java.util.List<FrameworkTaskSnapshot> tasks) {
        if (!enabled) return;
        int visible = -1;
        for (FrameworkTaskSnapshot task : tasks) {
            if (!task.isHome()) continue;
            final int area = chromeArea.getAsInt();
            if (task.taskId == contained && task.displayAreaFeatureId >= 0
                    && area != task.displayAreaFeatureId) departed(task.taskId);
            if (!task.visible || !matches(area, task.displayAreaFeatureId, task.displayId,
                    task.activityType, task.userId, task.componentName, task.topActivityName)) continue;
            visible = task.taskId;
            if (visible != lastVisible && visible != contained) route(area, task);
            break;
        }
        lastVisible = visible;
    }

    private void route(int area, FrameworkTaskSnapshot task) {
        if (!matches(area, task.displayAreaFeatureId, task.displayId, task.activityType,
                task.userId, task.componentName, task.topActivityName)) return;
        try {
            // No shell lock across the call into the owner of the active role lease.
            if (!launcher.presentPhoneHomeForLauncher(task.userId, task.componentName)) return;
            synchronized (this) {
                if (!enabled || chromeArea.getAsInt() != area || contained == task.taskId) return;
                final FrameworkTaskSnapshot current = FrameworkTaskSnapshotSource.findTask(
                        service, Display.DEFAULT_DISPLAY, task.taskId);
                if (current == null || current.userId != task.userId || !current.isHome()
                        || current.displayAreaFeatureId != area
                        || !task.componentName.equals(current.componentName)
                        || !task.topActivityName.equals(current.topActivityName)) return;
                restore();
                final Object container = containerOf(current, area);
                if (container == null) return;
                // Keep the HOME slot occupied without cancelling a start or disabling sibling tasks.
                setContained(container, true);
                contained = task.taskId;
                containedRoot = container == current.task ? task.taskId : current.rootTaskId;
            }
        } catch (ReflectiveOperationException | RemoteException | RuntimeException error) {
            Log.w("MagicDeskChromeHost", "cannot route phone chrome HOME", error);
        }
    }

    synchronized void departed(int taskId) {
        if (taskId == contained) restore();
    }

    synchronized void removed(int taskId) {
        if (taskId == contained) {
            contained = -1;
            containedRoot = -1;
        }
    }

    private void restore() {
        if (contained < 0) return;
        try {
            final Object task = containedRoot != contained ? findRoot(containedRoot)
                    : HiddenTaskApi.findTask(service, Display.INVALID_DISPLAY, contained);
            if (task != null) setContained(task, false);
            contained = -1;
            containedRoot = -1;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot restore phone chrome HOME", error);
        }
    }

    /**
     * Some firmware starts its launcher as a leaf below a new root HOME task. The task display area
     * keeps that root as its preferred focusable task, so containment acts on the root; a leaf that
     * shares its root with other tasks is left alone.
     */
    private Object containerOf(FrameworkTaskSnapshot task, int area) throws ReflectiveOperationException {
        if (task.rootTaskId == task.taskId) return task.task;
        final Object root = findRoot(task.rootTaskId);
        if (root == null || HiddenTaskApi.getTaskActivityType(root) != FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME
                || HiddenTaskApi.getTaskDisplayAreaFeatureId(root) != area) return null;
        final int[] children = HiddenTaskApi.getRootTaskChildTaskIds(root);
        return children.length == 1 && children[0] == task.taskId ? root : null;
    }

    private Object findRoot(int taskId) throws ReflectiveOperationException {
        for (Object root : HiddenTaskApi.getRootTaskInfos(service, Display.INVALID_DISPLAY)) {
            if (HiddenTaskApi.getTaskId(root) == taskId) return root;
        }
        return null;
    }

    private void setContained(Object task, boolean value) throws ReflectiveOperationException {
        final FrameworkWindowingApi api = FrameworkRuntime.current().windowing();
        final Object token = HiddenTaskApi.getTaskToken(task);
        final Object transaction = api.newTransaction();
        api.setFocusable(transaction, token, !value);
        api.setHidden(transaction, token, value);
        // A task display area returns its preferred root before any other; only a reorder clears it.
        if (value) api.reorder(transaction, token, false);
        ShellWindowTransitionExecutor.applyAtomic(service, api.transactionClass(), transaction);
    }
}
