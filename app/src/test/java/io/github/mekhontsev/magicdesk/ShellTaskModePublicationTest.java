package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ShellTaskModePublicationTest {
    @Test
    public void failedAdoptionStillPublishesModeAndCaptionSource() throws Exception {
        verify("""
                f.mFullscreenTaskArea.fail = true;
                f.onWindowingModeChanged(66, 42, 5, 1, 123, true, List.of());
                check(f.mCallback.errors == 1, "ownership error was swallowed");
                check(f.mCallback.error.contains("task=42 display=66")
                        && f.mCallback.error.contains("IllegalStateException: workspace incomplete"),
                        "ownership error lost its context or cause");
                check(f.mCallback.changes == 1 && f.mCallback.captionSource == 123,
                        "failed adoption suppressed caption refresh event");
                check(!f.mCallback.released, "failed adoption claimed a background release");
                check(f.mSelfTestTaskStackGuard.samples == 1, "mode observation was interrupted");
                """);
    }

    @Test
    public void successfulReleaseKeepsItsPublication() throws Exception {
        verify("""
                f.mFullscreenTaskArea.released = true;
                f.onWindowingModeChanged(66, 42, 1, 5, -1, false, List.of());
                check(f.mCallback.errors == 0 && f.mCallback.changes == 1 && f.mCallback.released,
                        "confirmed release was lost");
                """);
    }

    @Test
    public void fullscreenEntryWithoutAnOwnedPlaneIsPublishedAsSystemEntry() throws Exception {
        verify("""
                // Adoption takes ownership; the entry is classified before it.
                f.mFullscreenTaskArea.adopts = true;
                f.onWindowingModeChanged(66, 42, 5, 1, -1, true, List.of());
                check(f.mCallback.changes == 1 && f.mCallback.systemEntry,
                        "an adopted system fullscreen entry was attributed to MagicDesk");
                f.onWindowingModeChanged(66, 42, 1, 5, -1, true, List.of());
                check(f.mCallback.changes == 2 && !f.mCallback.systemEntry, "a freeform change was a fullscreen entry");
                f.mFullscreenTaskArea.owned = true;
                f.onWindowingModeChanged(66, 42, 5, 1, -1, true, List.of());
                check(f.mCallback.changes == 3 && !f.mCallback.systemEntry,
                        "MagicDesk's own fullscreen plane was published as a system entry");
                f.mFullscreenTaskArea.owned = false;
                f.mFullscreenTaskArea.fail = true;
                f.onWindowingModeChanged(66, 42, 5, 1, -1, true, List.of());
                check(f.mCallback.changes == 4 && f.mCallback.systemEntry,
                        "failed adoption lost the system entry");
                """);
    }

    @Test
    public void unrelatedTasksDoNotReachDesktopCaptionPolicy() throws Exception {
        verify("""
                f.mDesktopOwnership.remembered = false;
                f.onWindowingModeChanged(66, 42, 5, 1, 123, true, List.of());
                check(f.mCallback.changes == 0, "unowned task reached desktop policy");
                """);
    }

    private static void verify(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("""
                static final String TAG = "fixture";
                static class FrameworkTaskSnapshot { static final int WINDOWING_MODE_FULLSCREEN = 1; }
                static class Log { static void w(String tag, String message, Throwable error) {} }
                static class TaskDisplayAreaLaunchCommand {
                    static final int FAILURE_MESSAGE_LIMIT = 500;
                """ + RuntimeSourceFixture.methods("TaskDisplayAreaLaunchCommand", "causeChain") + """
                }
                static class Area {
                    boolean fail, released, owned, adopts;
                    boolean ownsFullscreenTask(int task) { return owned; }
                    boolean onWindowingModeChanged(Object service, int display, int task, int mode,
                            boolean focused, List<FrameworkTaskSnapshot> previousTasks) {
                        if (fail) throw new IllegalStateException("workspace incomplete");
                        if (adopts && mode == 1) owned = true;
                        return released;
                    }
                }
                static class Guard {
                    int samples;
                    void sample(String reason) { samples++; }
                }
                static class Ownership {
                    boolean remembered = true;
                    boolean isRememberedDesktopTask(int id) { return remembered; }
                }
                static class Callback {
                    int errors, changes, captionSource;
                    String error;
                    boolean released, systemEntry;
                    void onObserverError(String error) { errors++; this.error = error; }
                    void onWindowingModeChanged(int task, int previous, int mode, int source, boolean background,
                            boolean system) {
                        changes++; captionSource = source; released = background; systemEntry = system;
                    }
                }
                final Object mService = new Object();
                final Area mFullscreenTaskArea = new Area();
                final Guard mSelfTestTaskStackGuard = new Guard();
                final Ownership mDesktopOwnership = new Ownership();
                final Callback mCallback = new Callback();
                void callCallback(Runnable callback) { callback.run(); }
                public static void verify() {
                    Fixture f = new Fixture();
                """ + scenario + "}\n" + RuntimeSourceFixture.methods(
                "ShellTaskObserver", "onWindowingModeChanged"));
    }
}
