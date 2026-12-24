package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class WindowTaskObservationTest {
    @Test public void firmwareLauncherIsNeitherContentNorCover() throws Exception {
        RuntimeSourceFixture.verify("""
                static class RemoteException extends Exception {}
                static class Handler { Handler(Object looper) {} }
                static class Looper { static Object getMainLooper() { return null; } }
                record ComponentName(String getPackageName) {}
                record Task(int id, int type, String name, Integer types) {
                    Task(int id, int type, String name) { this(id, type, name, null); }
                }
                static class FrameworkWindowingCompat {
                    static FrameworkWindowingCompat current() { return new FrameworkWindowingCompat(); }
                    Integer readRequestedVisibleTypes(Object t) throws ReflectiveOperationException { return ((Task)t).types; }
                }
                static class FrameworkTaskObservationSource {
                    static boolean isRequestingImmersive(int types) { return (types & 1) == 0; }
                }
                static class FrameworkTaskSnapshot { static final int ACTIVITY_TYPE_HOME = 2; }
                static class FrameworkTaskEvents {
                    interface Sample { void read() throws ReflectiveOperationException; }
                    static java.io.Closeable observeChanges(Object service, Handler handler, Sample read,
                            java.util.function.Consumer<Exception> failure) { sample = read; failed = failure; return null; }
                }
                static FrameworkTaskEvents.Sample sample;
                static java.util.function.Consumer<Exception> failed;
                static List<Task> tasks = new ArrayList<>();
                static List<Integer> removed = new ArrayList<>();
                static class HiddenTaskApi {
                    static Object getService() { return null; }
                    static List<?> getTasks(Object service, int display, int max) { return List.copyOf(tasks); }
                    static int getTaskActivityType(Object t) { return ((Task)t).type; }
                    static int getTaskId(Object t) { return ((Task)t).id; }
                    static int getTaskUserId(Object t) { return 0; }
                    static ComponentName getTaskTopActivity(Object t) { return new ComponentName(((Task)t).name); }
                    static boolean removeTask(Object service, int id) { removed.add(id); return true; }
                }
                interface IWindowDisplayObserver {
                    void changed(int task, int user, String name, int immersive) throws RemoteException;
                    void failed(String reason) throws RemoteException;
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("WindowTaskObservation", "WindowTaskObservation")
                        .replace("static Closeable", "static java.io.Closeable") + """
                public static void verify() throws Exception {
                    var seen = new ArrayList<Integer>();
                    var modes = new ArrayList<Integer>();
                    WindowTaskObservation.open(9, new IWindowDisplayObserver() {
                        public void changed(int task, int user, String name, int immersive) { seen.add(task); modes.add(immersive); }
                        public void failed(String reason) {}
                    });
                    tasks.add(new Task(1, 2, "launcher"));
                    sample.read();
                    check(seen.equals(List.of(-1)) && removed.isEmpty(), "launcher reported as the application");
                    tasks.add(0, new Task(5, 1, "app"));
                    sample.read();
                    check(seen.equals(List.of(-1, 5)) && removed.isEmpty(), "launcher below the application");
                    for (int home = 10; home < 13; home++) {
                        tasks.add(0, new Task(home, 2, "launcher"));
                        sample.read();
                        sample.read();
                        check(removed.size() == home - 9 && seen.size() == 2, "covered application " + removed + seen);
                        tasks.remove(0);
                    }
                    tasks.add(0, new Task(13, 2, "launcher"));
                    try { sample.read(); throw new AssertionError("endless launcher removal"); }
                    catch (IllegalStateException expected) { check(removed.size() == 3, "removal not bounded"); }
                    tasks.clear();
                    check(modes.equals(List.of(-1, -1)), "unavailable insets reported as a request");
                    sample.read();
                    check(seen.equals(List.of(-1, 5, -1)), "closed application not reported");
                    for (int types : new int[]{1, 0, 1}) {
                        tasks.clear();
                        tasks.add(new Task(6, 1, "app", types));
                        sample.read();
                    }
                    check(modes.equals(List.of(-1, -1, -1, 0, 1, 0)), "immersive request " + modes);
                }
                """);
    }
}
