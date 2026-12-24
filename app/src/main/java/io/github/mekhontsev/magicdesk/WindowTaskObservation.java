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

    private synchronized void read(Object service, int displayId) throws ReflectiveOperationException {
        Top top = EMPTY;
        int cover = -1;
        for (Object task : HiddenTaskApi.getTasks(service, displayId, SAMPLE)) {
            if (HiddenTaskApi.getTaskActivityType(task) == FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME) {
                if (cover < 0) cover = HiddenTaskApi.getTaskId(task);
                continue;
            }
            var component = HiddenTaskApi.getTaskTopActivity(task);
            if (component != null) top = new Top(HiddenTaskApi.getTaskId(task),
                    HiddenTaskApi.getTaskUserId(task), component.getPackageName(), immersive(task));
            // HOME alone, or below the application, is never this window's content.
            if (cover >= 0) uncover(service, cover);
            break;
        }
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
