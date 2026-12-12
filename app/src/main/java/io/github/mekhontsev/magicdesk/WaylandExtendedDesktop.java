package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import io.github.mekhontsev.magicdesk.wayland.WaylandSession;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * The outputs of one whole Wayland desktop, each shown on its own display.
 *
 * <p>The session's nested compositor opens one toplevel for each output announced through
 * {@code magicdesk_desktop_outputs_v1} and keeps each output where it is announced. A desktop
 * starts with one output, placed where its launch shows it. {@link #extend} adds an output for
 * every display that shows none yet, and a display that disconnects loses its output, while the
 * desktop runs; the compositor moves that output's windows to the others. Positions follow the
 * user's {@link DisplayArrangement} with each output as large as its toplevel, so displays that
 * touch stay touching, and are announced again whenever a size, the arrangement or the displays
 * change. Each output opens in its own full-screen whole-desktop viewer, an ordinary
 * {@link WaylandActivity} with its own Surface, density, input and lifetime. A compositor that
 * does not implement the protocol keeps one window, and extending it fails.
 *
 * <p>An output's scale is its display's: the scale the desktop's user last chose there in the
 * desktop's own display settings ({@link LinuxDisplayScales}), or else its viewer's automatic one.
 */
final class WaylandExtendedDesktop implements WaylandSessions.Listener, DisplayManager.DisplayListener {
    private static final String TAG = "MagicDeskWaylandExtended";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService CATALOG = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "MagicDeskWaylandExtended");
        thread.setDaemon(true);
        return thread;
    });
    /** Bound for the compositor to open, and the viewers to show, every requested output. */
    private static final long OUTPUTS_TIMEOUT_MS = 60_000;

    private final WaylandSessions.Session mSession;
    /** Main thread. */
    private final WaylandDesktopOutputs mOutputs = new WaylandDesktopOutputs();
    private Map<Integer, DisplayArrangement.Screen> mArranged = Map.of();
    private long mArrangementGeneration;
    private List<WaylandSession.DesktopOutput> mPublished = List.of();
    private Context mContext;
    private String mEntryPath;
    private Consumer<Throwable> mPending;
    private boolean mOpening;
    /**
     * Main thread. Outputs whose viewer is opening, to its display. A viewer takes its toplevel
     * only after it starts, so an output stays here until it is hosted, moves or goes.
     */
    private final Map<Integer, Integer> mViewers = new HashMap<>();
    private boolean mWatchingDisplays;
    private boolean mClosed;
    private final Runnable mTimeout = () -> finish(new IOException(
            "the Linux desktop did not open all of its outputs; run Continue setup for this Linux environment"));

    WaylandExtendedDesktop(final WaylandSessions.Session session) {
        mSession = session;
        session.listen(this);
    }

    /**
     * Shows {@code entryPath}, a whole Wayland desktop, with one output on each of
     * {@code displays}; the first is primary. A running session of the entry gains outputs on
     * the displays that show none; otherwise the entry starts on the first display. Reads the
     * guest catalog on the caller's thread, which is the task command queue. {@code done} runs
     * once on the main thread with null or the first failure; displays already shown stay shown.
     */
    static void start(final Context context, final String entryPath, final List<Integer> displays,
            final Consumer<Throwable> done) {
        final String key;
        try {
            final DesktopEntry entry = DesktopEntrySource.GUEST.read(context, entryPath);
            if (!(entry instanceof DesktopApplicationShortcut shortcut)
                    || !LinuxDesktopDisplayLaunch.isWholeDesktop(shortcut)) {
                throw new IllegalStateException("not a Linux desktop entry: " + entryPath);
            }
            if (shortcut.graphics.protocol() != GraphicalProtocol.WAYLAND) {
                throw new IllegalStateException("not a Wayland desktop: " + entryPath);
            }
            validate(displays);
            key = RecentApplications.describe(context, shortcut, entryPath).key();
        } catch (IOException | RuntimeException error) {
            MAIN.post(() -> done.accept(error));
            return;
        }
        // The launch holds the defaults until the session it extends claims them itself.
        final Object launch = new Object();
        ExtendedDisplayDefaults.claimShared(launch, displays);
        final Consumer<Throwable> complete = error -> {
            TaskCommandQueue.execute(() -> ExtendedDisplayDefaults.dropShared(launch));
            done.accept(error);
        };
        final WaylandSessions.Session running = running(key);
        if (running != null) {
            MAIN.post(() -> running.extension.extend(context, entryPath, displays, complete));
            return;
        }
        LinuxDesktopDisplayLaunch.start(context, entryPath, displays.get(0), error -> MAIN.post(() -> {
            if (error != null) {
                complete.accept(error);
                return;
            }
            final WaylandSessions.Session session = running(key);
            if (session == null) {
                complete.accept(new IllegalStateException("the Linux desktop session ended while starting"));
                return;
            }
            // The launch's viewer on the first display shows the first output.
            session.extension.mOutputs.place(WaylandDesktopOutputs.FIRST, displays.get(0));
            session.extension.mViewers.put(WaylandDesktopOutputs.FIRST, displays.get(0));
            session.extension.extend(context, entryPath, displays, complete);
        }));
    }

    private static void validate(final List<Integer> displays) {
        if (displays.size() < 2 || displays.size() > ExtendedDisplayLayout.MONITOR_LIMIT
                || displays.stream().distinct().count() != displays.size()) {
            throw new IllegalArgumentException("an extended desktop spans two to "
                    + ExtendedDisplayLayout.MONITOR_LIMIT + " distinct displays");
        }
    }

    /** The running whole-desktop session of a recipe, or null. */
    private static WaylandSessions.Session running(final String key) {
        for (final WaylandSessions.Session session : WaylandSessions.list()) {
            if (session.extension != null && !session.stopped() && session.recipeWindow(key) >= 0) return session;
        }
        return null;
    }

    /**
     * Main thread. Gives every display of {@code displays} an output, reusing an unplaced one
     * first, and opens a viewer for each output on its display. {@code complete} runs once when
     * all of them show, or with a failure.
     */
    void extend(final Context context, final String entryPath, final List<Integer> displays,
            final Consumer<Throwable> complete) {
        if (mClosed || mSession.stopped()) {
            complete.accept(new IllegalStateException("the Linux desktop session ended"));
            return;
        }
        if (mPending != null) {
            complete.accept(new IllegalStateException("the Linux desktop is already being extended"));
            return;
        }
        mContext = context.getApplicationContext();
        mEntryPath = entryPath;
        watchDisplays();
        observePlacement();
        if (!mOutputs.extend(displays, ExtendedDisplayLayout.MONITOR_LIMIT)) {
            Log.w(TAG, "the desktop already has " + ExtendedDisplayLayout.MONITOR_LIMIT + " outputs");
        }
        claimDisplays();
        mPending = complete;
        // EVENT_WAIT: window changes map and show each output; expiry reports the outputs that
        // did not open and leaves the shown ones in place.
        MAIN.postDelayed(mTimeout, OUTPUTS_TIMEOUT_MS);
        Log.i(TAG, "extending the desktop to displays " + displays + ": outputs " + mOutputs.outputs());
        refreshArrangement();
        changed();
    }

    /** Main thread. See {@link WaylandDesktopOutputs#windowFor}. */
    long windowFor(final List<WaylandSession.Window> catalog, final int displayId) {
        return mOutputs.windowFor(catalog, displayId);
    }

    /** Main thread. Announces the current outputs; the session calls this before its command starts. */
    void publish() {
        if (mClosed) return;
        watchDisplays();
        final List<WaylandSession.DesktopOutput> outputs = mOutputs.layout(mSession.windows(), mArranged);
        mPublished = outputs;
        mSession.desktopOutputs(outputs);
    }

    /**
     * Main thread. The desktop's user chose {@code scale}, in 120ths, for {@code output}: its
     * display keeps it, and the output's viewer applies it.
     */
    void scaleChosen(final int output, final int scale) {
        if (mClosed) return;
        observePlacement();
        final Integer displayId = mOutputs.outputs().get(output);
        final Context context = MagicDeskApplication.applicationContext();
        final android.view.Display display = displayId == null || displayId < 0 ? null
                : context.getSystemService(DisplayManager.class).getDisplay(displayId);
        if (display == null) {
            Log.w(TAG, "output " + output + " shows on no display; its scale is not kept");
            return;
        }
        LinuxDisplayScales.save(context, display, scale);
        Log.i(TAG, "display " + displayId + " keeps Linux desktop scale " + scale + "/120");
        // Viewers apply their display's scale when the session changes.
        mSession.changed();
    }

    void arrangementChanged() {
        if (!mClosed && mOutputs.size() > 1) refreshArrangement();
    }

    @Override public void changed() {
        if (mClosed) return;
        if (mSession.stopped()) {
            close();
            return;
        }
        observePlacement();
        final List<WaylandSession.DesktopOutput> outputs = mOutputs.layout(mSession.windows(), mArranged);
        if (!outputs.equals(mPublished)) {
            mPublished = outputs;
            mSession.desktopOutputs(outputs);
        }
        openNext();
    }

    @Override public void onDisplayAdded(final int displayId) { }

    @Override public void onDisplayChanged(final int displayId) {
        if (mOutputs.outputOn(displayId) != null) arrangementChanged();
    }

    @Override public void onDisplayRemoved(final int displayId) {
        LinuxDisplayScales.removed(displayId);
        if (mClosed || !mOutputs.remove(displayId)) return;
        // The compositor moves the windows of a removed output to the others; the last output
        // stays and shows wherever the desktop opens next.
        Log.i(TAG, "display " + displayId + " disconnected; outputs " + mOutputs.outputs());
        claimDisplays();
        refreshArrangement();
        changed();
    }

    /** Main thread. Ends extension; the session is ending. */
    void close() {
        if (mClosed) return;
        mClosed = true;
        mSession.unlisten(this);
        if (mWatchingDisplays) displays().unregisterDisplayListener(this);
        mWatchingDisplays = false;
        finish(new IllegalStateException("the Linux desktop session ended"));
        TaskCommandQueue.execute(() -> ExtendedDisplayDefaults.dropShared(this));
    }

    /**
     * Main thread. A placed output may outlive its display, whichever display it shows on and
     * whether or not the desktop was ever extended, so the desktop follows displays from its
     * first announcement until it closes.
     */
    private void watchDisplays() {
        if (mWatchingDisplays) return;
        mWatchingDisplays = true;
        displays().registerDisplayListener(this, MAIN);
    }

    private static DisplayManager displays() {
        return MagicDeskApplication.applicationContext().getSystemService(DisplayManager.class);
    }

    /**
     * An output shows on the display where a viewer of its toplevel is. A display that is gone
     * places nothing, even before its removal is reported or while its viewer is still closing,
     * and an output still placed there loses it.
     */
    private void observePlacement() {
        final DisplayManager displays = displays();
        for (final int displayId : mOutputs.displays()) {
            if (displays.getDisplay(displayId) == null) mOutputs.remove(displayId);
        }
        final List<WaylandSession.Window> catalog = mSession.windows();
        for (final HostedWindowPresentation.Observation observation : mSession.presentation.observations()) {
            if (displays.getDisplay(observation.displayId()) == null) continue;
            mOutputs.observe(catalog, observation.windowId(), observation.displayId());
        }
    }

    /** Main thread. Opens a viewer for the next output that has mapped but shows nowhere. */
    private void openNext() {
        if (mPending == null || mOpening) return;
        final WaylandDesktopOutputs.ViewerRequest next = mOutputs.nextViewer(mSession.windows(),
                window -> mSession.hostTaskId(window) >= 0, mSession.presentation::showsWholeDesktopOn, mViewers);
        if (next.output() != 0) {
            mOpening = true;
            open(next.displayId(), next.window());
            return;
        }
        if (next.complete()) {
            Log.i(TAG, "the desktop shows outputs " + mOutputs.outputs());
            finish(null);
        }
    }

    private void open(final int displayId, final long window) {
        final Context context = mContext;
        final String entryPath = mEntryPath;
        TaskCommandQueue.execute(() -> {
            final DesktopLaunchRequest request;
            final String uniqueId;
            try {
                final DesktopEntry entry = DesktopEntrySource.GUEST.read(context, entryPath);
                if (!(entry instanceof DesktopApplicationShortcut shortcut)) {
                    throw new IllegalStateException("not a Linux desktop entry: " + entryPath);
                }
                request = ApplicationEntryLauncher.present(
                        DesktopLaunchRequest.from(shortcut, DesktopLaunchArguments.empty(), entryPath),
                        ToolLaunchTarget.display(displayId), DesktopLaunchPresentation.forMode(DesktopLaunchMode.FULLSCREEN));
                uniqueId = DesktopDisplayCatalog.require(displayId, null).uniqueId;
            } catch (IOException | RuntimeException error) {
                MAIN.post(() -> opened(error));
                return;
            }
            MAIN.post(() -> {
                if (mClosed || mPending == null) {
                    opened(null);
                    return;
                }
                Log.i(TAG, "showing window " + window + " on display " + displayId);
                GraphicalApplicationLaunch.reopen(new StandaloneDesktopLaunchContext(context, displayId, uniqueId),
                        request, GraphicalSessions.desktopOutput(mSession, window),
                        result -> opened(result.succeeded() ? null : new IllegalStateException(result.error)));
            });
        });
    }

    private void opened(final Throwable error) {
        mOpening = false;
        if (error != null) {
            finish(error);
            return;
        }
        changed();
    }

    private void finish(final Throwable error) {
        MAIN.removeCallbacks(mTimeout);
        // A later extension may open again what did not open now.
        if (error != null) mViewers.clear();
        final Consumer<Throwable> pending = mPending;
        mPending = null;
        if (pending != null) pending.accept(error);
    }

    /** Secondary displays with an output keep a fullscreen default while the session runs. */
    private void claimDisplays() {
        final List<Integer> displays = mOutputs.displays();
        TaskCommandQueue.execute(() -> {
            ExtendedDisplayDefaults.dropShared(this);
            ExtendedDisplayDefaults.claimShared(this, displays);
        });
    }

    /** Reads the live arrangement off the main thread, then announces the outputs again. */
    private void refreshArrangement() {
        final long generation = ++mArrangementGeneration;
        CATALOG.execute(() -> {
            Map<Integer, DisplayArrangement.Screen> arranged = new LinkedHashMap<>();
            try {
                final DisplayArrangementSet set = DisplayArrangementSet.of(DesktopDisplayCatalog.read());
                final DisplayArrangement arrangement = set.resolve();
                for (final DisplayArrangementSet.Member member : set.members()) {
                    final DisplayArrangement.Screen screen = arrangement.screen(member.key());
                    if (screen != null) arranged.put(member.displayId(), screen);
                }
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "display arrangement unavailable; outputs stay in one row", error);
                arranged = Map.of();
            }
            final Map<Integer, DisplayArrangement.Screen> result = arranged;
            MAIN.post(() -> {
                if (mClosed || generation != mArrangementGeneration) return;
                mArranged = result;
                changed();
            });
        });
    }
}
