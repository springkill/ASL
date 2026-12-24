package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.widget.Toast;

import java.io.IOException;
import java.util.List;

/** Opens a running Linux session's whole-desktop viewer fullscreen on a chosen display. */
final class LinuxDesktopPlacement {
    private LinuxDesktopPlacement() {
    }

    static void open(final Activity activity, final DesktopDisplayInfo display) {
        final List<GraphicalSessions.Session> sessions = GraphicalSessions.list().stream()
                .filter(session -> session.ready() && !session.stopped() && session.desktop())
                .toList();
        if (sessions.isEmpty()) {
            UiDialogs.builder(activity).setTitle(R.string.display_linux_desktop)
                    .setMessage(R.string.display_linux_desktop_none)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.graphics_title, (dialog, which) -> openSessions(activity))
                    .show();
        } else if (sessions.size() == 1) {
            launch(activity, sessions.get(0), display);
        } else {
            final String[] names = sessions.stream().map(GraphicalSessions.Session::name).toArray(String[]::new);
            UiDialogs.builder(activity).setTitle(R.string.display_linux_desktop)
                    .setItems(names, (dialog, which) -> launch(activity, sessions.get(which), display))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }
    }

    private static void launch(final Activity activity, final GraphicalSessions.Session session,
            final DesktopDisplayInfo display) {
        try {
            final DesktopLaunchPresentation fullscreen = DesktopLaunchPresentation.forMode(DesktopLaunchMode.FULLSCREEN);
            if (showOpen(activity, session, 0, display.id, display.uniqueId, fullscreen,
                    error -> report(activity, error))) return;
            // Every display has its own viewer task. Without a new one Android would add this
            // viewer to the task of another display or session.
            ToolApplications.open(activity, session.windowIntent(activity, 0),
                    ToolLaunchTarget.resolve("display", display.id, DesktopRuntimeBridge.workspaceDisplayIds()),
                    display.uniqueId, fullscreen.withInstancePolicy(DesktopTaskInstancePolicy.CREATE_NEW),
                    error -> report(activity, error));
        } catch (RuntimeException error) {
            report(activity, error);
        }
    }

    /** {@link #showOpen} for a tool that opens windows on its own display. */
    static boolean showOpen(final Activity activity, final GraphicalSessions.Session session, final long window,
            final BuiltInWindowLauncher.Callback callback) {
        return showOpen(activity, session, window, activity.getDisplay() == null ? 0 : activity.getDisplay().getDisplayId(),
                null, DesktopLaunchPresentation.automatic(), callback);
    }

    /**
     * Main thread. Brings forward the viewer that already shows this desktop on the display.
     * A second viewer there would hide the first one and share its Linux output. Returns false
     * when the display has no such viewer and the caller has to open one.
     */
    private static boolean showOpen(final Activity activity, final GraphicalSessions.Session session, final long window,
            final int displayId, final String uniqueId, final DesktopLaunchPresentation presentation,
            final BuiltInWindowLauncher.Callback callback) {
        final int taskId = session.presentation().wholeDesktopTask(displayId, window);
        if (taskId < 0) return false;
        final InteractiveActivityLaunch.OwnTaskResult local =
                InteractiveActivityLaunch.showOwnTask(activity, taskId, displayId, presentation);
        if (local != InteractiveActivityLaunch.OwnTaskResult.NEEDS_PLACEMENT)
            return local == InteractiveActivityLaunch.OwnTaskResult.SHOWN;
        final ToolLaunchTarget target = ToolLaunchTarget.resolve("display", displayId,
                DesktopRuntimeBridge.workspaceDisplayIds());
        TaskCommandQueue.execute(() -> {
            try {
                final TaskRepository.Snapshot snapshot = TaskRepository.loadAllNow();
                if (!snapshot.available) throw new IOException(snapshot.error);
                final TaskRepository.TaskEntry task = snapshot.tasks.stream().filter(item -> item.taskId == taskId
                        && activity.getPackageName().equals(item.packageName)
                        && AppProfile.current(activity).owns(item.userId))
                        .findFirst().orElseThrow(() -> new IOException("Linux desktop window has closed; open it again"));
                ApplicationTaskPlacement.place(task, target, uniqueId, presentation, result ->
                        complete(activity, callback, result.success ? null : new IOException(result.message)));
            } catch (IOException | RuntimeException error) {
                complete(activity, callback, error);
            }
        });
        return true;
    }

    private static void complete(final Activity activity, final BuiltInWindowLauncher.Callback callback,
            final Throwable error) {
        activity.runOnUiThread(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed()) callback.onComplete(error);
        });
    }

    private static void openSessions(final Activity activity) {
        try {
            ToolApplications.openSibling(activity, GraphicalSessionsActivity.createIntent(activity),
                    error -> report(activity, error));
        } catch (RuntimeException error) {
            report(activity, error);
        }
    }

    private static void report(final Activity activity, final Throwable error) {
        if (error == null) return;
        activity.runOnUiThread(() -> Toast.makeText(activity,
                error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(),
                Toast.LENGTH_LONG).show());
    }
}
