package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

public final class ExternalDisplayDesktopAutoStartTest {
    private static final String FAKES = """
            static int settingsReads, catalogReads, registrations, unregistrations, diagnostics, audits;
            static boolean setupComplete = true;
            static boolean allowed = true, shellReady = true, authorized = true,
                    selfTest, transition, locked, catalogFails, deferDesktop;
            static DisplayConnectionLayout layout;
            static List<String> linuxStarts = new ArrayList<>();
            static List<String> extended = new ArrayList<>();
            static List<Integer> inputSelections = new ArrayList<>();
            static Throwable linuxError;
            static List<TaskRepository.ActionCallback> pendingDesktops = new ArrayList<>();
            static List<DesktopDisplayInfo> catalog = new ArrayList<>();
            static List<Runnable> queue = new ArrayList<>();
            static List<Runnable> posted = new ArrayList<>();
            static List<DesktopDisplayInfo> started = new ArrayList<>();
            static List<String> journal = new ArrayList<>();
            static TaskRepository.ActionResult nextResult = new TaskRepository.ActionResult(true, "Desktop opened");
            static class Build { static class VERSION { static int SDK_INT = 36; } }
            static class Display { static final int DEFAULT_DISPLAY = 0; }
            static class Log {
                static void i(String tag, String message) { }
                static void w(String tag, String message, Throwable error) { }
            }
            static class JSONObject { JSONObject put(String key, Object value) { return this; } }
            static class JSONException extends RuntimeException { }
            static class DesktopDisplayInfo {
                final int id; final String source; final boolean owned, canHostDesktop;
                DesktopDisplayInfo(int id, String source, boolean owned, boolean canHostDesktop) {
                    this.id = id; this.source = source; this.owned = owned; this.canHostDesktop = canHostDesktop;
                }
                boolean isDefaultDisplay() { return id == 0; }
            }
            static class TaskRepository {
                interface ActionCallback { void onComplete(ActionResult result); }
                static class ActionResult {
                    final boolean success; final String message;
                    ActionResult(boolean success, String message) { this.success = success; this.message = message; }
                }
            }
            static class RuntimeCapabilities { static boolean allowsDesktop(int sdk) { return allowed && sdk >= 35; } }
            static class ShellAccess {
                static boolean isReady() { return shellReady; }
                static String usefulMessage(Throwable error) { return error.getMessage(); }
            }
            static class MagicDeskSettings {
                static class Values { DisplayConnectionLayout displayConnection; }
                static Values load() {
                    settingsReads++;
                    Values values = new Values();
                    values.displayConnection = layout;
                    return values;
                }
            }
            static class DesktopDisplayCatalog {
                static DesktopDisplayInfo[] read() throws IOException {
                    catalogReads++;
                    if (catalogFails) throw new IOException("shell restarted");
                    return catalog.toArray(new DesktopDisplayInfo[0]);
                }
            }
            static class DeviceSetupManager {
                static class Audit { boolean canEnterMagicDesk() { return setupComplete; } }
                static boolean isRuntimeAuthorized() { return authorized; }
                static Runnable onAudit;
                static Audit audit(Context context) {
                    check(context != null, "audit context");
                    audits++;
                    if (onAudit != null) onAudit.run();
                    return new Audit();
                }
                static void authorizeRuntime(Context context) { authorized = true; }
            }
            static class DesktopSelfTestRunState { static boolean isActive() { return selfTest; } }
            static class DesktopOperations {
                static boolean isSessionTransitionInProgress() { return transition; }
                static boolean showDesktop(DesktopDisplayInfo display, TaskRepository.ActionCallback callback) {
                    started.add(display);
                    if (deferDesktop) pendingDesktops.add(callback);
                    else callback.onComplete(nextResult);
                    return true;
                }
            }
            static class CompatibilityDiagnostics {
                static void record(String code, String message, String detail) {
                    check(code.equals("DISPLAY-AUTOSTART-001") || code.equals("DISPLAY-AUTOSTART-002")
                            || code.equals("DISPLAY-AUTOSTART-003"),
                            "diagnostic code");
                    diagnostics++;
                }
            }
            static class DesktopAutomationEventJournal {
                static void record(String type, String operation, boolean success, String detail, JSONObject data) {
                    check(type.equals("display") && operation.equals("autoStart"), "journal identity");
                    journal.add(detail);
                }
                static void record(String type, String operation, boolean success, String detail) {
                    journal.add(detail);
                }
            }
            static class LinuxDesktopDisplayLaunch {
                static void start(Context context, String entry, int displayId,
                        java.util.function.Consumer<Throwable> complete) {
                    check(context != null, "launch context");
                    linuxStarts.add(displayId + " " + entry);
                    complete.accept(linuxError);
                }
            }
            static class X11ExtendedDesktop {
                static void start(Context context, String entry, List<Integer> displays,
                        java.util.function.Consumer<Throwable> complete) {
                    check(context != null, "extension context");
                    extended.add("x11 " + displays + " " + entry);
                    complete.accept(linuxError);
                }
            }
            static class WaylandExtendedDesktop {
                static void start(Context context, String entry, List<Integer> displays,
                        java.util.function.Consumer<Throwable> complete) {
                    check(context != null, "extension context");
                    extended.add("wayland " + displays + " " + entry);
                    complete.accept(linuxError);
                }
            }
            interface Consumer<T> extends java.util.function.Consumer<T> { }
            enum GraphicalProtocol { X11, WAYLAND }
            record GraphicalLaunchOptions(GraphicalProtocol protocol) { }
            static class DesktopEntry { }
            static class DesktopApplicationShortcut extends DesktopEntry {
                final GraphicalLaunchOptions graphics;
                DesktopApplicationShortcut(GraphicalLaunchOptions graphics) { this.graphics = graphics; }
            }
            static class DesktopEntrySource {
                static final DesktopEntrySource GUEST = new DesktopEntrySource();
                DesktopEntry read(Context context, String path) throws IOException {
                    check(context != null, "catalog context");
                    if (path.contains("missing")) throw new IOException("entry removed");
                    return new DesktopApplicationShortcut(new GraphicalLaunchOptions(
                            path.contains("plasma") ? GraphicalProtocol.WAYLAND : GraphicalProtocol.X11));
                }
            }
            static class MagicDeskRuntime {
                static Object selectInputDisplay(int displayId, TaskRepository.ActionCallback callback) {
                    inputSelections.add(displayId);
                    callback.onComplete(new TaskRepository.ActionResult(true, "selected"));
                    return null;
                }
            }
            static class TaskCommandQueue { static void execute(Runnable operation) { queue.add(operation); } }
            static class Intent { static final String ACTION_USER_PRESENT = "android.intent.action.USER_PRESENT"; }
            static class IntentFilter { final String action; IntentFilter(String action) { this.action = action; } }
            static abstract class BroadcastReceiver { abstract void onReceive(Context context, Intent intent); }
            static class KeyguardManager { boolean isKeyguardLocked() { return locked; } }
            static class Handler { boolean post(Runnable runnable) { posted.add(runnable); return true; } }
            static class Context {
                BroadcastReceiver receiver;
                <T> T getSystemService(Class<T> type) { return type.cast(new KeyguardManager()); }
                void registerReceiver(BroadcastReceiver receiver, IntentFilter filter, String permission, Handler handler) {
                    check(filter.action.equals(Intent.ACTION_USER_PRESENT) && permission == null && handler != null,
                            "unlock receiver registration");
                    check(this.receiver == null, "unlock receiver registered twice");
                    this.receiver = receiver;
                    registrations++;
                }
                void unregisterReceiver(BroadcastReceiver receiver) {
                    check(this.receiver == receiver, "unknown receiver unregistered");
                    this.receiver = null;
                    unregistrations++;
                }
            }
            static final String TAG = "test";
            final Context mContext = new Context();
            final Handler mHandler = new Handler();
            final Set<Integer> mAwaitingUnlock = new LinkedHashSet<>();
            BroadcastReceiver mUnlockReceiver;
            volatile boolean mDestroyed;
            static void runQueue() {
                List<Runnable> work = new ArrayList<>(queue);
                queue.clear();
                work.forEach(Runnable::run);
            }
            static void drain() {
                while (!queue.isEmpty() || !posted.isEmpty()) {
                    List<Runnable> work = new ArrayList<>(queue);
                    work.addAll(posted);
                    queue.clear();
                    posted.clear();
                    work.forEach(Runnable::run);
                }
            }
            static void reset() {
                Build.VERSION.SDK_INT = 36;
                settingsReads = catalogReads = registrations = unregistrations = diagnostics = audits = 0;
                setupComplete = true;
                allowed = shellReady = authorized = true;
                selfTest = transition = locked = catalogFails = deferDesktop = false;
                layout = new DisplayConnectionLayout(DisplayConnectionLayout.Role.DESKTOP,
                        DisplayConnectionLayout.Role.NONE, "");
                linuxError = null;
                catalog.clear(); queue.clear(); posted.clear(); started.clear(); journal.clear();
                linuxStarts.clear(); pendingDesktops.clear(); extended.clear(); inputSelections.clear();
                nextResult = new TaskRepository.ActionResult(true, "Desktop opened");
            }
            """;

    private static String autoStart() throws Exception {
        return (RuntimeSourceFixture.methods("ExternalDisplayDesktopAutoStart", "onDisplayAdded",
                        "onDisplayRemoved", "destroy", "qualifies", "evaluate", "startExtended", "runSteps", "refuseDesktop",
                        "find", "awaitUnlock", "resumeAfterUnlock", "unregisterUnlockReceiver", "report")
                + admission() + layout()).replace("org.json.", "");
    }

    /** The settings model's start order, without its JSON form. */
    private static String layout() throws Exception {
        return "record DisplayConnectionLayout(Role external, Role builtIn, String linuxEntry) {\n"
                + "enum Role { NONE, DESKTOP, LINUX }\n"
                + "record Step(int displayId, Role role) { }\n"
                + RuntimeSourceFixture.methods("DisplayConnectionLayout", "active", "spansLinux", "steps") + "}\n";
    }

    /** The shared admission, run against this fixture's setup, self-test and transition state. */
    static String admission() throws Exception {
        return "static class DesktopStartAdmission {\n"
                + RuntimeSourceFixture.methods("DesktopStartAdmission", "blocked", "authorize") + "}\n";
    }

    @Test public void onlyAttachedOutputsQualify() throws Exception {
        RuntimeSourceFixture.verify(FAKES + """
                public static void verify() {
                    for (String source : List.of("wired", "wireless", "overlay")) {
                        check(qualifies(new DesktopDisplayInfo(5, source, false, true)), source + " rejected");
                    }
                    check(!qualifies(new DesktopDisplayInfo(5, "overlay", true, true)),
                            "MagicDesk's own simulated display started a second Desktop");
                    check(!qualifies(new DesktopDisplayInfo(5, "virtual", false, true)),
                            "another application's virtual display started Desktop");
                    check(!qualifies(new DesktopDisplayInfo(5, "virtual", true, true)),
                            "a MagicDesk virtual display started Desktop");
                    check(!qualifies(new DesktopDisplayInfo(5, "wired", false, false)),
                            "a display that needs the portable path started without an Activity");
                    check(!qualifies(new DesktopDisplayInfo(0, "phone", false, true)), "phone display qualified");
                    check(!qualifies(new DesktopDisplayInfo(2, "internal", false, true)), "built-in panel qualified");
                    check(!qualifies(new DesktopDisplayInfo(5, "unknown", false, true)), "unknown source qualified");
                    check(!qualifies(null), "missing display qualified");
                }
                """ + autoStart());
    }

    @Test public void arrivalStartsDesktopOnlyWhenEnabledAndUncontended() throws Exception {
        RuntimeSourceFixture.verify(FAKES + """
                public static void verify() {
                    Fixture f = new Fixture();
                    DesktopDisplayInfo wired = new DesktopDisplayInfo(7, "wired", false, true);

                    reset(); catalog.add(wired); layout = new DisplayConnectionLayout(
                            DisplayConnectionLayout.Role.NONE, DisplayConnectionLayout.Role.NONE, "");
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && catalogReads == 0 && journal.isEmpty(), "disabled setting started Desktop");

                    reset(); catalog.add(wired); Build.VERSION.SDK_INT = 34; authorized = false;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && audits == 0
                            && journal.equals(List.of("display=7 Desktop requires Android 15")),
                            "API 34 admitted Desktop: " + journal);

                    reset(); catalog.add(wired); shellReady = false;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && journal.get(0).contains("privileged service"),
                            "started without the shell");

                    reset(); catalog.add(wired);
                    f.onDisplayAdded(0); drain();
                    check(queue.isEmpty() && started.isEmpty() && catalogReads == 0, "default display arrival evaluated");

                    reset(); catalog.add(wired);
                    f.onDisplayAdded(7); drain();
                    check(started.size() == 1 && started.get(0) == wired, "connected wired display did not start Desktop");
                    check(journal.contains("display=7 desktop started") && diagnostics == 0, "start not reported");

                    reset(); catalog.add(new DesktopDisplayInfo(8, "overlay", true, true));
                    f.onDisplayAdded(8); drain();
                    check(started.isEmpty() && journal.isEmpty(), "owned simulated display started Desktop");

                    reset();
                    f.onDisplayAdded(9); drain();
                    check(started.isEmpty() && journal.isEmpty(), "a display that left before evaluation started Desktop");

                    reset(); catalog.add(wired); catalogFails = true;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && journal.size() == 1
                            && journal.get(0).contains("display catalog unavailable"), "catalog failure hidden");

                    reset(); catalog.add(wired); selfTest = true;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && journal.equals(List.of("display=7 a self-test is running")),
                            "started during a self-test");

                    reset(); catalog.add(wired); transition = true;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && journal.get(0).contains("transition"), "interrupted a transition");

                    reset(); catalog.add(wired);
                    f.onDisplayAdded(7); drain();
                    check(started.size() == 1 && audits == 0, "an authorized runtime repeated the startup audit");

                    reset(); catalog.add(wired); authorized = false;
                    f.onDisplayAdded(7); drain();
                    check(started.size() == 1 && audits == 1 && authorized,
                            "a passing startup audit did not authorize the start");

                    reset(); catalog.add(wired); authorized = false; setupComplete = false;
                    f.onDisplayAdded(7); drain();
                    check(started.isEmpty() && !authorized && journal.get(0).contains("device setup is incomplete"),
                            "started with incomplete device setup");

                    reset(); catalog.add(wired); authorized = false; locked = true;
                    f.onDisplayAdded(7); drain();
                    check(audits == 0, "audited behind the keyguard");
                    f.onDisplayRemoved(7);

                    reset(); catalog.add(wired);
                    nextResult = new TaskRepository.ActionResult(false, "HOME unavailable");
                    f.onDisplayAdded(7); drain();
                    check(started.size() == 1 && diagnostics == 1 && journal.contains("display=7 HOME unavailable"),
                            "failed start was not diagnosed");
                }
                """ + autoStart());
    }

    @Test public void lockedPhoneDefersEveryArrivalUntilUnlock() throws Exception {
        RuntimeSourceFixture.verify(FAKES + """
                public static void verify() {
                    Fixture f = new Fixture();
                    reset();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    catalog.add(new DesktopDisplayInfo(8, "wireless", false, true));
                    locked = true;
                    f.onDisplayAdded(7); f.onDisplayAdded(8); drain();
                    check(started.isEmpty(), "started behind the keyguard");
                    check(registrations == 1 && f.mContext.receiver != null, "one unlock receiver expected");

                    locked = false;
                    f.mContext.receiver.onReceive(f.mContext, new Intent()); drain();
                    check(started.size() == 2 && started.get(0).id == 7 && started.get(1).id == 8,
                            "unlock did not start the waiting displays");
                    check(unregistrations == 1 && f.mContext.receiver == null && f.mAwaitingUnlock.isEmpty(),
                            "unlock receiver retained");

                    reset();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    locked = true;
                    f.onDisplayAdded(7); runQueue();
                    locked = false;
                    drain();
                    check(started.size() == 1 && f.mContext.receiver == null && registrations == 1
                            && unregistrations == 1, "an unlock before the receiver was registered was lost");

                    reset();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    locked = true;
                    f.onDisplayAdded(7); drain();
                    f.onDisplayRemoved(7);
                    check(unregistrations == 1 && f.mContext.receiver == null,
                            "a disconnected display kept waiting for unlock");

                    reset();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    locked = true;
                    f.onDisplayAdded(7); drain();
                    layout = new DisplayConnectionLayout(DisplayConnectionLayout.Role.NONE,
                            DisplayConnectionLayout.Role.NONE, ""); locked = false;
                    f.mContext.receiver.onReceive(f.mContext, new Intent()); drain();
                    check(started.isEmpty(), "unlock ignored a setting turned off meanwhile");

                    reset();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    locked = true;
                    f.onDisplayAdded(7); drain();
                    f.destroy();
                    check(f.mContext.receiver == null && f.mAwaitingUnlock.isEmpty(), "destroy retained the receiver");
                    f.onDisplayAdded(7); drain();
                    check(queue.isEmpty() && started.isEmpty() && catalogReads == 1, "destroyed runtime evaluated");

                    reset();
                    Fixture stopping = new Fixture();
                    catalog.add(new DesktopDisplayInfo(7, "wired", false, true));
                    authorized = false;
                    stopping.onDisplayAdded(7);
                    // The runtime stops while the queued evaluation runs its startup audit.
                    DeviceSetupManager.onAudit = () -> stopping.mDestroyed = true;
                    drain();
                    DeviceSetupManager.onAudit = null;
                    check(started.isEmpty(), "a stopped runtime started Desktop");
                }
                """ + autoStart());
    }

    @Test public void onlyArrivalReachesTheAutoStart() throws Exception {
        RuntimeSourceFixture.verify("""
                static class RuntimeDisplayCoordinator { enum Change { ADDED, CHANGED, REMOVED } }
                static List<String> calls = new ArrayList<>();
                static class AutoStart {
                    void onDisplayAdded(int id) { calls.add("added " + id); }
                    void onDisplayRemoved(int id) { calls.add("removed " + id); }
                }
                static class Session {
                    void handleDisplayStateChanged(int id, boolean removed) { calls.add("session " + id + " " + removed); }
                }
                static class Input {
                    void releaseForSessionClose(int id, java.util.function.Consumer<Boolean> done) { calls.add("release " + id); }
                    void reconcileSoftwareKeyboardPolicy() { }
                }
                final AutoStart mDisplayAutoStart = new AutoStart();
                Session mDesktopSession = new Session();
                Input mDisplayInput = new Input();
                public static void verify() {
                    Fixture f = new Fixture();
                    f.handleDisplayStateChanged(4, RuntimeDisplayCoordinator.Change.CHANGED);
                    check(calls.equals(List.of("session 4 false")), "a changed display reached the auto-start: " + calls);
                    calls.clear();
                    f.handleDisplayStateChanged(4, RuntimeDisplayCoordinator.Change.ADDED);
                    check(calls.equals(List.of("added 4", "session 4 false")), "arrival: " + calls);
                    calls.clear();
                    f.handleDisplayStateChanged(4, RuntimeDisplayCoordinator.Change.REMOVED);
                    check(calls.equals(List.of("removed 4", "session 4 true", "release 4")), "removal: " + calls);
                }
                """ + RuntimeSourceFixture.methods("MagicDeskRuntimeService", "handleDisplayStateChanged"));
        RuntimeSourceFixture.verify("""
                static class SecondaryDisplayWindowing {
                    static void recoverPending() { }
                    static void onDisplayRemoved(int id) { }
                }
                interface Listener { void onDisplayStateChanged(int displayId, Change change); }
                enum Change { ADDED, CHANGED, REMOVED }
                static List<String> calls = new ArrayList<>();
                final Listener mListener = (id, change) -> calls.add(change + " " + id);
                boolean mStarted;
                static void record(String operation, int displayId) { }
                public static void verify() {
                    Fixture f = new Fixture();
                    f.onDisplayAdded(3); f.onDisplayChanged(3); f.onDisplayRemoved(3);
                    check(calls.isEmpty(), "a stopped coordinator published: " + calls);
                    f.mStarted = true;
                    f.onDisplayAdded(3); f.onDisplayChanged(3); f.onDisplayRemoved(3);
                    check(calls.equals(List.of("ADDED 3", "CHANGED 3", "REMOVED 3")), "display events: " + calls);
                }
                """ + RuntimeSourceFixture.methods("RuntimeDisplayCoordinator", "onDisplayAdded",
                        "onDisplayChanged", "onDisplayRemoved").replace("@Override", ""));
    }

    @Test public void layoutStartsEachDisplayInOrder() throws Exception {
        RuntimeSourceFixture.verify(FAKES + """
                static DisplayConnectionLayout roles(DisplayConnectionLayout.Role external,
                        DisplayConnectionLayout.Role builtIn) {
                    return new DisplayConnectionLayout(external, builtIn, "/g/xfce.desktop");
                }
                public static void verify() {
                    final DisplayConnectionLayout.Role NONE = DisplayConnectionLayout.Role.NONE;
                    final DisplayConnectionLayout.Role DESKTOP = DisplayConnectionLayout.Role.DESKTOP;
                    final DisplayConnectionLayout.Role LINUX = DisplayConnectionLayout.Role.LINUX;
                    Fixture f = new Fixture();
                    DesktopDisplayInfo wired = new DesktopDisplayInfo(7, "wired", false, true);
                    DesktopDisplayInfo phone = new DesktopDisplayInfo(0, "phone", false, true);

                    reset(); catalog.add(wired); catalog.add(phone); layout = roles(DESKTOP, DESKTOP);
                    deferDesktop = true;
                    f.onDisplayAdded(7); drain();
                    check(started.equals(List.of(wired)), "the built-in Desktop did not wait for the external one");
                    pendingDesktops.remove(0).onComplete(nextResult); drain();
                    check(started.equals(List.of(wired, phone)), "the built-in Desktop did not follow");
                    pendingDesktops.remove(0).onComplete(nextResult); drain();
                    check(journal.equals(List.of("display=7 desktop started", "display=0 desktop started")),
                            "both Desktops not reported: " + journal);

                    reset(); catalog.add(wired); catalog.add(phone); layout = roles(LINUX, DESKTOP);
                    f.onDisplayAdded(7); drain();
                    check(linuxStarts.equals(List.of("7 /g/xfce.desktop")) && started.equals(List.of(phone)),
                            "Linux on the external display, Desktop on the built-in one: " + linuxStarts);
                    check(journal.equals(List.of("display=7 Linux desktop started", "display=0 desktop started")),
                            "Linux layout not reported: " + journal);

                    reset(); catalog.add(wired); catalog.add(phone); layout = roles(DESKTOP, LINUX);
                    f.onDisplayAdded(7); drain();
                    check(started.equals(List.of(wired)) && linuxStarts.equals(List.of("0 /g/xfce.desktop")),
                            "Desktop on the external display, Linux on the built-in one");

                    reset(); catalog.add(wired); layout = roles(LINUX, NONE);
                    Build.VERSION.SDK_INT = 34; shellReady = false; authorized = false;
                    f.onDisplayAdded(7); drain();
                    check(linuxStarts.size() == 1 && started.isEmpty() && audits == 0,
                            "a Linux desktop required Desktop's prerequisites");

                    reset(); catalog.add(wired); catalog.add(phone); layout = roles(LINUX, DESKTOP);
                    linuxError = new IllegalStateException("no Linux desktop is selected");
                    f.onDisplayAdded(7); drain();
                    check(diagnostics == 1 && journal.get(0).equals("display=7 no Linux desktop is selected"),
                            "Linux failure hidden: " + journal);
                    check(started.equals(List.of(phone)), "a failed external step cancelled the built-in one");

                    reset(); catalog.add(wired); catalog.add(phone); layout = roles(DESKTOP, DESKTOP);
                    nextResult = new TaskRepository.ActionResult(false, "HOME unavailable");
                    f.onDisplayAdded(7); drain();
                    check(started.equals(List.of(wired, phone)) && diagnostics == 2,
                            "a failed Desktop start cancelled the next display");

                    reset(); catalog.add(wired); catalog.add(phone); layout = roles(DESKTOP, DESKTOP);
                    deferDesktop = true;
                    f.onDisplayAdded(7); drain();
                    f.destroy();
                    pendingDesktops.remove(0).onComplete(nextResult); drain();
                    check(started.equals(List.of(wired)), "a stopped runtime started the next display");

                    f = new Fixture();
                    for (final DisplayConnectionLayout.Role builtIn : DisplayConnectionLayout.Role.values()) {
                        reset(); catalog.add(wired); catalog.add(phone); layout = roles(LINUX, builtIn); selfTest = true;
                        f.onDisplayAdded(7); drain();
                        check(linuxStarts.isEmpty() && extended.isEmpty() && started.isEmpty()
                                && journal.equals(List.of("display=7 a self-test is running")),
                                "a self-test's display started the user's Linux desktop: " + journal);
                    }

                    reset(); catalog.add(wired); catalog.add(phone); layout = roles(LINUX, LINUX);
                    f.onDisplayAdded(7); drain();
                    check(extended.equals(List.of("x11 [7, 0] /g/xfce.desktop")) && linuxStarts.isEmpty()
                            && started.isEmpty(), "Linux on both displays was not one extended desktop: " + extended);
                    check(inputSelections.equals(List.of(7)) && journal.equals(List.of("display=7 Linux desktop extended")),
                            "the extended desktop did not route input to its primary display: " + journal);

                    reset(); catalog.add(wired); catalog.add(phone);
                    layout = new DisplayConnectionLayout(LINUX, LINUX, "/g/plasma.desktop");
                    f.onDisplayAdded(7); drain();
                    check(extended.equals(List.of("wayland [7, 0] /g/plasma.desktop")) && linuxStarts.isEmpty()
                            && inputSelections.equals(List.of(7)),
                            "a Wayland desktop did not open one output per display: " + extended);

                    reset(); catalog.add(wired); catalog.add(phone);
                    layout = new DisplayConnectionLayout(LINUX, LINUX, "/g/missing.desktop");
                    f.onDisplayAdded(7); drain();
                    check(extended.isEmpty() && inputSelections.isEmpty() && diagnostics == 1
                            && journal.equals(List.of("display=7 entry removed")),
                            "an unreadable desktop entry was hidden: " + journal);

                    reset(); catalog.add(wired); catalog.add(phone); layout = roles(LINUX, LINUX); shellReady = false;
                    f.onDisplayAdded(7); drain();
                    check(extended.size() == 1 && inputSelections.isEmpty(),
                            "an extended desktop required the privileged service or selected input without it");

                    reset(); catalog.add(wired); catalog.add(phone); layout = roles(LINUX, LINUX);
                    linuxError = new IllegalStateException("the running Linux desktop has 1 output(s)");
                    f.onDisplayAdded(7); drain();
                    check(diagnostics == 1 && inputSelections.isEmpty()
                            && journal.equals(List.of("display=7 the running Linux desktop has 1 output(s)")),
                            "an extension failure was hidden: " + journal);

                    reset(); catalog.add(wired); catalog.add(new DesktopDisplayInfo(0, "phone", false, false));
                    layout = roles(DESKTOP, DESKTOP);
                    f = new Fixture();
                    f.onDisplayAdded(7); drain();
                    check(started.equals(List.of(wired))
                            && journal.get(1).equals("display=0 the display cannot host Desktop"),
                            "an unavailable built-in Desktop was started: " + journal);
                }
                """ + autoStart());
    }

    @Test public void layoutDefaultsOffAndPersists() throws Exception {
        final MagicDeskSettings.Values defaults = MagicDeskSettings.Values.defaults();
        assertEquals(DisplayConnectionLayout.OFF, defaults.displayConnection);
        assertEquals(DisplayConnectionLayout.OFF,
                MagicDeskSettings.Values.fromJson(new org.json.JSONObject()).displayConnection);
        final DisplayConnectionLayout layout = new DisplayConnectionLayout(DisplayConnectionLayout.Role.LINUX,
                DisplayConnectionLayout.Role.DESKTOP, "/magicdesk-guest/user/env/applications/xfce.desktop");
        defaults.displayConnection = layout;
        assertEquals(layout, defaults.copy().displayConnection);
        assertEquals(layout, MagicDeskSettings.Values.fromJson(defaults.toJson()).displayConnection);
        assertEquals(DisplayConnectionLayout.OFF, DisplayConnectionLayout.fromJson(
                new org.json.JSONObject().put("external", "SPAN").put("builtIn", "")));
        assertEquals(List.of(new DisplayConnectionLayout.Step(9, DisplayConnectionLayout.Role.LINUX),
                new DisplayConnectionLayout.Step(0, DisplayConnectionLayout.Role.DESKTOP)), layout.steps(9));
        assertTrue(DisplayConnectionLayout.OFF.steps(9).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> layout.steps(0));
        assertEquals(DisplayConnectionLayout.Role.NONE, DisplayConnectionLayout.ACTIONS.get(0));
        final String entry = layout.linuxEntry();
        for (final DisplayConnectionLayout.Role action : DisplayConnectionLayout.ACTIONS) {
            for (final DisplayConnectionLayout.Placement placement : DisplayConnectionLayout.Placement.values()) {
                final DisplayConnectionLayout choice = DisplayConnectionLayout.of(action, placement, entry);
                assertEquals("a later Linux choice keeps the selected entry", entry, choice.linuxEntry());
                assertTrue(choice.isChoice());
                assertEquals(action, choice.action());
                if (action == DisplayConnectionLayout.Role.NONE) {
                    assertFalse("doing nothing starts nothing anywhere", choice.active());
                    continue;
                }
                assertEquals(placement, choice.placement());
                assertEquals(List.of(new DisplayConnectionLayout.Step(9, action)), choice.steps(9).subList(0, 1));
                assertEquals(placement == DisplayConnectionLayout.Placement.ALL ? 2 : 1, choice.steps(9).size());
                assertEquals(action == DisplayConnectionLayout.Role.LINUX
                        && placement == DisplayConnectionLayout.Placement.ALL, choice.spansLinux());
            }
        }
        assertFalse(layout.spansLinux());
        assertFalse("Settings cannot describe a layout with different roles", layout.isChoice());
        final String render = RuntimeSourceFixture.methods("SettingsView", "render");
        assertTrue(render.contains("mDisplayConnection.setText(displayConnectionLabel(mActivity, settings.displayConnection))"));
        assertFalse("a Linux layout does not depend on Desktop availability",
                render.contains("mDisplayConnectionRow.setEnabled(mDesktopSettingsAvailable"));
    }
}
