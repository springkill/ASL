package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import java.io.Closeable;

/** Task identity and optional insets from the same event. No workspace, window-geometry sampler or task controller. */
final class WindowTaskObservation {
    private record Top(int taskId, int userId, String packageName, int immersive) { }
    private static final Top EMPTY = new Top(-1, -1, "", -1);
    private final IWindowDisplayObserver observer;
    // Firmware may answer a new display with its own HOME, over the application once it starts.
    private static final int SAMPLE = 4, HOME_REMOVALS = 3;
    private int homeRemovals, removedHome = -1;
    private Top last;

    private WindowTaskObservation(IWindowDisplayObserver observer) { this.observer = observer; }

    static Closeable open(int displayId, IWindowDisplayObserver observer) throws ReflectiveOperationException {
        var watch = new WindowTaskObservation(observer);
        Object service = HiddenTaskApi.getService();
        return FrameworkTaskEvents.observeChanges(service, new Handler(Looper.getMainLooper()),
                () -> watch.read(service, displayId), watch::failed);
    }

    /** The firmware launcher is never this window's content, alone or below the application. */
    private static Object application(java.util.List<?> tasks) throws ReflectiveOperationException {
        for (Object task : tasks) if (!home(task)) return task;
        return null;
    }

    private static boolean home(Object task) throws ReflectiveOperationException {
        return HiddenTaskApi.getTaskActivityType(task) == FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME;
    }

    private static Top top(Object task, boolean includeInsets) throws ReflectiveOperationException {
        var component = task == null ? null : HiddenTaskApi.getTaskTopActivity(task);
        return component == null ? EMPTY : new Top(HiddenTaskApi.getTaskId(task), HiddenTaskApi.getTaskUserId(task),
                component.getPackageName(), includeInsets ? immersive(task) : -1);
    }

    static void requireTop(int displayId, int taskId, int userId, String packageName) throws ReflectiveOperationException {
        var current = top(application(HiddenTaskApi.getTasks(HiddenTaskApi.getService(), displayId, SAMPLE)), false);
        if (current.taskId != taskId || current.userId != userId || !packageName.equals(current.packageName))
            throw new IllegalStateException("Application window changed");
    }

    private synchronized void read(Object service, int displayId) throws ReflectiveOperationException {
        var tasks = HiddenTaskApi.getTasks(service, displayId, SAMPLE);
        Object task = application(tasks);
        if (task != null && home(tasks.get(0))) uncover(service, HiddenTaskApi.getTaskId(tasks.get(0)));
        Top top = top(task, true);
        if (top.equals(last)) return;
        try { observer.changed(top.taskId, top.userId, top.packageName, top.immersive); }
        catch (RemoteException error) { throw new IllegalStateException("Window observer disconnected", error); }
        last = top;
    }

    private void uncover(Object service, int home) throws ReflectiveOperationException {
        // One removal reports several stack changes; only a new launcher task is another attempt.
        if (home == removedHome) return;
        if (++homeRemovals > HOME_REMOVALS || !HiddenTaskApi.removeTask(service, home))
            throw new IllegalStateException("The launcher covers the application window");
        removedHome = home;
    }

    private static int immersive(Object task) {
        try {
            Integer types = FrameworkWindowingCompat.current().readRequestedVisibleTypes(task);
            return types == null ? -1 : FrameworkTaskObservationSource.isRequestingImmersive(types) ? 1 : 0;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return -1;
        }
    }

    private void failed(Exception error) {
        try { observer.failed(error.toString()); }
        catch (RemoteException ignored) { /* Owner death retires the display and listener. */ }
    }
}
