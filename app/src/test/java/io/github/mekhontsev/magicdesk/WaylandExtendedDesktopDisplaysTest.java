package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/** A whole Wayland desktop's outputs never keep a display that is gone. */
public final class WaylandExtendedDesktopDisplaysTest {
    private static final String FAKES = """
            static final Set<Integer> live = new HashSet<>();
            static int registrations, unregistrations;
            static final List<HostedWindowPresentation.Observation> observations = new ArrayList<>();
            static final List<WaylandSession.Window> catalog = new ArrayList<>();
            static class Display { }
            static class Handler { void postDelayed(Runnable task, long delay) { } void removeCallbacks(Runnable task) { } }
            static class DisplayManager {
                interface DisplayListener { void onDisplayRemoved(int displayId); }
                Display getDisplay(int id) { return live.contains(id) ? new Display() : null; }
                void registerDisplayListener(Object listener, Handler handler) { registrations++; }
                void unregisterDisplayListener(Object listener) { unregistrations++; }
            }
            static final DisplayManager MANAGER = new DisplayManager();
            static class Context {
                Context getApplicationContext() { return this; }
                @SuppressWarnings("unchecked") <T> T getSystemService(Class<T> type) { return (T) MANAGER; }
            }
            static class MagicDeskApplication { static Context applicationContext() { return new Context(); } }
            static class Log {
                static void i(String tag, String message) { }
                static void w(String tag, String message) { }
            }
            static class LinuxDisplayScales { static void removed(int displayId) { } }
            static class ExtendedDisplayLayout { static final int MONITOR_LIMIT = 4; }
            static class HostedWindowPresentation {
                record Observation(int displayId, long windowId) { }
                List<Observation> observations() { return observations; }
            }
            static class WaylandSession {
                record Window(long id, long parent, boolean mapped, int desktopOutput) { }
                record DesktopOutput(int output) { }
            }
            static class Session {
                final HostedWindowPresentation presentation = new HostedWindowPresentation();
                List<WaylandSession.Window> windows() { return catalog; }
                boolean stopped() { return false; }
                void desktopOutputs(List<WaylandSession.DesktopOutput> outputs) { }
                void unlisten(Object listener) { }
            }
            interface Consumer<T> extends java.util.function.Consumer<T> { }
            static class TaskCommandQueue { static void execute(Runnable task) { task.run(); } }
            static class ExtendedDisplayDefaults { static void dropShared(Object owner) { } }
            static class WaylandDesktopOutputs {
                static final int FIRST = 1;
                static final int UNPLACED = -1;
                private final Map<Integer, Integer> mOutputs = new LinkedHashMap<>();
                private int mNext = FIRST + 1;
                private int mPrimaryDisplay = UNPLACED;
                WaylandDesktopOutputs() { mOutputs.put(FIRST, UNPLACED); }
                List<WaylandSession.DesktopOutput> layout(List<WaylandSession.Window> catalog, Map<Integer, Object> arranged) {
                    return List.of();
                }
            """;

    private static String desktop() throws Exception {
        return FAKES
                + RuntimeSourceFixture.methods("WaylandDesktopOutputs", "outputs", "size", "outputOn", "displays",
                        "place", "extend", "remove", "observe", "windows")
                + "}\n"
                + "static class Desktop implements DisplayManager.DisplayListener {\n"
                + "    static final String TAG = \"test\";\n"
                + "    static final Handler MAIN = new Handler();\n"
                + "    static final long OUTPUTS_TIMEOUT_MS = 1;\n"
                + "    final Session mSession = new Session();\n"
                + "    final WaylandDesktopOutputs mOutputs = new WaylandDesktopOutputs();\n"
                + "    Map<Integer, Object> mArranged = Map.of();\n"
                + "    List<WaylandSession.DesktopOutput> mPublished = List.of();\n"
                + "    boolean mClosed, mWatchingDisplays;\n"
                + "    Context mContext; String mEntryPath; Consumer<Throwable> mPending;\n"
                + "    final Map<Integer, Integer> mViewers = new HashMap<>();\n"
                + "    final Runnable mTimeout = () -> { };\n"
                + "    void claimDisplays() { }\n"
                + "    void refreshArrangement() { }\n"
                + "    void changed() { observePlacement(); }\n"
                + RuntimeSourceFixture.methods("WaylandExtendedDesktop", "publish", "watchDisplays", "displays",
                        "observePlacement", "extend", "onDisplayRemoved", "close", "finish")
                + "}\n";
    }

    @Test public void aSingleDisplayDesktopReleasesItsDisplayWhenItDisconnects() throws Exception {
        RuntimeSourceFixture.verify(desktop() + """
                public static void verify() {
                    live.addAll(List.of(0, 57));
                    Desktop desktop = new Desktop();
                    desktop.publish();
                    check(registrations == 1, "a desktop opened on one display did not follow displays");
                    catalog.add(new WaylandSession.Window(5, 0, true, 1));
                    observations.add(new HostedWindowPresentation.Observation(57, 5));
                    desktop.changed();
                    check(desktop.mOutputs.outputs().equals(Map.of(1, 57)), "viewer did not place the output");

                    // The display disconnects while its viewer is still reported there.
                    live.remove(57);
                    desktop.onDisplayRemoved(57);
                    desktop.changed();
                    check(desktop.mOutputs.outputs().equals(Map.of(1, -1)),
                            "a closing viewer placed the output on a removed display: " + desktop.mOutputs.outputs());

                    live.add(59);
                    desktop.extend(new Context(), "plasma", List.of(59, 0), error -> { });
                    check(desktop.mOutputs.outputs().equals(Map.of(1, 59, 2, 0)),
                            "the reconnected display did not reuse the output: " + desktop.mOutputs.outputs());
                    check(registrations == 1, "extension followed displays twice");
                    desktop.close();
                    check(unregistrations == 1, "a closed desktop kept following displays");
                }
                """);
    }

    @Test public void anUnreportedRemovalDoesNotKeepADisplay() throws Exception {
        RuntimeSourceFixture.verify(desktop() + """
                public static void verify() {
                    live.addAll(List.of(0, 59));
                    Desktop desktop = new Desktop();
                    desktop.mOutputs.place(1, 57);
                    desktop.extend(new Context(), "plasma", List.of(59, 0), error -> { });
                    check(desktop.mOutputs.outputs().equals(Map.of(1, 59, 2, 0)),
                            "an output kept a display that is gone: " + desktop.mOutputs.outputs());
                }
                """);
    }
}
