package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Keeps unassigned physical mice where they are while Android shows applications in Linux windows.
 *
 * <p>Some firmware sends every mouse without a display association to the newest display, private
 * window displays included, and leaves it on the dead display after that one is removed. Such mice
 * are associated with the display they are on before a private display is added. The association
 * outlives the last private display: only a later ordinary display gives Android a valid default again.
 * Ordinary and Desktop input control suspends this guard and owns all input associations itself.
 */
final class WindowMouseGuard {
    interface Host extends InputRoutingLease.Api {
        /** The identity of a connected display that can hold a mouse: never a private window display. */
        String displayUniqueId(int displayId) throws IOException;
        boolean present(String displayUniqueId) throws IOException;
        String inventory() throws IOException;
        /** Report mouse and display changes only while requested. */
        void observe(boolean enabled);
        void failed(IOException error);
    }

    private interface Action { void run() throws IOException; }

    private final Host mHost;
    private final InputRoutingLease mLease;
    // A private display was added after the last ordinary one.
    private boolean mExposed;
    private boolean mSuspended;
    private int mOutput = -1;
    private String mTarget;

    WindowMouseGuard(final Host host, final InputRoutingLease.Storage storage) {
        mHost = host;
        mLease = new InputRoutingLease(host, storage);
    }

    /** A previous service left mice associated. Its private displays are gone, the stale default is not. */
    synchronized void adopt() {
        guarded(() -> {
            mTarget = mLease.adopt();
            if (mTarget == null) return;
            expose();
            pin();
        });
    }

    /** Before a private display is added for a window shown on {@code outputDisplayId}. */
    synchronized void prepare(final int outputDisplayId) {
        if (!mExposed) mTarget = null;
        mOutput = outputDisplayId;
        guarded(() -> { expose(); pin(); });
    }

    /** The Linux desktop moved to another display; its mouse goes with it. */
    synchronized void follow(final int outputDisplayId) {
        if (!mExposed || mOutput == outputDisplayId) return;
        mOutput = outputDisplayId;
        guarded(() -> { mTarget = mHost.displayUniqueId(outputDisplayId); pin(); });
    }

    synchronized void mouseAdded() { if (mExposed) guarded(this::pin); }

    synchronized void displayRemoved() { if (mExposed) guarded(this::pin); }

    /** Android chose a valid default display again, as it would without this guard. */
    synchronized void ordinaryDisplayAdded() {
        if (!mExposed) return;
        guarded(() -> {
            if (!mSuspended) mLease.release();
            mExposed = false;
            mTarget = null;
            mHost.observe(false);
        });
    }

    synchronized void suspend() {
        mSuspended = true;
        guarded(mLease::release);
    }

    /** Input control ended with the mice on {@code displayId}. */
    synchronized void resume(final int displayId) {
        mSuspended = false;
        if (!mExposed) return;
        guarded(() -> {
            mTarget = displayId < 0 ? null : identity(displayId);
            pin();
        });
    }

    synchronized Set<String> ports() { return mLease.ports(); }

    private void expose() {
        if (mExposed) return;
        mExposed = true;
        mHost.observe(true);
    }

    private void pin() throws IOException {
        if (mSuspended) return;
        final String dump = mHost.inventory();
        final var state = FrameworkInputRoutingSnapshot.parse(dump);
        if (mTarget == null || !mHost.present(mTarget)) mTarget = current(state);
        final Set<String> owned = mLease.ports();
        final Set<String> ports = new LinkedHashSet<>();
        for (final var mouse : DesktopInputDeviceDiscovery.read(dump).physicalMice) {
            final String port = mouse.location;
            // An existing association, including the user's own, already keeps its mouse in place.
            if (owned.contains(port) || !state.uniqueIds.containsKey(port)
                    && !state.runtimePorts.containsKey(port) && !state.staticPorts.containsKey(port)) ports.add(port);
        }
        mLease.retarget(mTarget, ports, state);
    }

    private String current(final FrameworkInputRoutingSnapshot state) throws IOException {
        String target = state.pointerDisplayId == null ? null : identity(state.pointerDisplayId);
        if (target == null && mOutput >= 0) target = identity(mOutput);
        return target != null ? target : mHost.displayUniqueId(0);
    }

    private String identity(final int displayId) {
        try { return mHost.displayUniqueId(displayId); }
        catch (IOException gone) { return null; }
    }

    private void guarded(final Action action) {
        // A window remains usable with touch when Android refuses an association.
        try { action.run(); }
        catch (IOException error) { mHost.failed(error); }
        catch (RuntimeException error) { mHost.failed(new IOException(error)); }
    }
}
