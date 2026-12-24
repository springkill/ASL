package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;

import io.github.mekhontsev.magicdesk.hosted.GuestFileBridge;
import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public final class LinuxDocumentServersTest {
    private static LinuxHomeProvider.Home home(String scope) {
        return new LinuxHomeProvider.Home("app:id", scope, "Linux", null, () -> {
            throw new AssertionError("A reserved home must not start a file helper");
        });
    }

    /** Helpers that hold their store until the test reports their exit. */
    private static final class Helpers implements LinuxDocumentServers.Connector {
        final List<LinuxDocumentServers.Server> started = new ArrayList<>();
        final List<LinuxDocumentServers.Server> cancelled = new ArrayList<>();
        @Override public void connect(LinuxDocumentServers.Server server) throws IOException {
            started.add(server);
            server.files = new GuestFileBridge("", "0".repeat(64));
            server.command = () -> cancelled.add(server);
        }
        void browse(String scope) throws IOException {
            LinuxDocumentServers.call(home(scope), this, files -> null);
        }
    }

    private static FutureTask<Closeable> reserve(String scope) {
        var request = new FutureTask<>(() -> LinuxDocumentServers.reserve(scope));
        new Thread(request, "reserve").start();
        return request;
    }

    @Test public void reservationExcludesOnlyItsOwnHomeAndNeverStartsAHelper() throws Exception {
        String scope = "app:10100:/linux/instances/a";
        var home = home(scope);
        try (var first = LinuxDocumentServers.reserve(scope);
             var other = LinuxDocumentServers.reserve("app:10100:/linux/instances/ab");
             var executor = LinuxDocumentServers.reserve("shell:2000:/linux/instances/a")) {
            assertThrows(IOException.class, () -> LinuxDocumentServers.reserve(scope));
            assertThrows(IOException.class, () -> LinuxDocumentServers.call(home, files -> null));
        }
        try (var next = LinuxDocumentServers.reserve(scope)) {
            assertThrows(IOException.class, () -> LinuxDocumentServers.reserve(scope));
        }
    }

    @Test public void lateCleanupCannotReleaseAnotherReservation() throws Exception {
        String scope = "shell:2000:/home";
        var old = LinuxDocumentServers.reserve(scope);
        old.close();
        try (var active = LinuxDocumentServers.reserve(scope)) {
            old.close();
            assertThrows(IOException.class, () -> LinuxDocumentServers.reserve(scope));
        }
    }

    @Test public void idleHelperLeavesBeforeTheStoreIsHandedOver() throws Exception {
        String scope = "app:10100:/linux/instances/idle", neighbour = "app:10100:/linux/instances/neighbour";
        var helpers = new Helpers();
        helpers.browse(scope);
        helpers.browse(scope);
        helpers.browse(neighbour);
        assertEquals(2, helpers.started.size());
        var request = reserve(scope);
        assertThrows(java.util.concurrent.TimeoutException.class, () -> request.get(200, TimeUnit.MILLISECONDS));
        assertThrows(IOException.class, () -> helpers.browse(scope));
        helpers.browse(neighbour);
        assertTrue("An idle helper leaves by itself", helpers.cancelled.isEmpty());
        helpers.started.get(0).exited("");
        // EVENT_WAIT: the reported exit completes the reservation.
        request.get(5, TimeUnit.SECONDS).close();
        helpers.browse(scope);
        assertEquals("Only the reserved home restarted its helper", 3, helpers.started.size());
        helpers.started.forEach(server -> server.exited(""));
    }

    @Test public void expiredHelperStillHoldsItsStoreUntilItsProcessExits() throws Exception {
        String scope = "app:10100:/linux/instances/expired";
        var helpers = new Helpers();
        helpers.browse(scope);
        helpers.started.get(0).expire();
        var request = reserve(scope);
        assertThrows(java.util.concurrent.TimeoutException.class, () -> request.get(200, TimeUnit.MILLISECONDS));
        helpers.started.get(0).exited("");
        // EVENT_WAIT: the reported exit completes the reservation.
        request.get(5, TimeUnit.SECONDS).close();
    }

    @Test public void browsingRightAfterExpiryStartsAnotherHelper() throws Exception {
        String scope = "app:10100:/linux/instances/reopened";
        var helpers = new Helpers();
        helpers.browse(scope);
        helpers.started.get(0).expire();
        helpers.browse(scope);
        assertEquals(2, helpers.started.size());
        // The late exit of the first helper does not end the second one.
        helpers.started.get(0).exited("");
        helpers.browse(scope);
        assertEquals(2, helpers.started.size());
        helpers.started.get(1).exited("");
    }

    @Test public void activeFileUseKeepsTheStore() throws Exception {
        String scope = "app:10100:/linux/instances/active";
        var helpers = new Helpers();
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var reading = new FutureTask<>(() -> LinuxDocumentServers.call(home(scope), helpers, files -> {
            entered.countDown();
            try { assertTrue(finish.await(10, TimeUnit.SECONDS)); }
            catch (InterruptedException interrupted) { throw new IOException(interrupted); }
            return "content";
        }));
        new Thread(reading, "read").start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        var refused = assertThrows(IOException.class, () -> LinuxDocumentServers.reserve(scope));
        assertEquals("Linux files are in use", refused.getMessage());
        assertTrue(helpers.cancelled.isEmpty());
        helpers.browse(scope);
        finish.countDown();
        assertEquals("content", reading.get(5, TimeUnit.SECONDS));
        assertEquals("The refused operation left the helper running", 1, helpers.started.size());
        helpers.started.get(0).exited("");
    }

    @Test public void movingALibraryReservesEveryStoreBelowIt() throws Exception {
        String library = "app:10100:/library", store = library + "/instances/one";
        var helpers = new Helpers();
        helpers.browse(store);
        var request = reserve(library);
        assertThrows(java.util.concurrent.TimeoutException.class, () -> request.get(200, TimeUnit.MILLISECONDS));
        helpers.started.get(0).exited("");
        // EVENT_WAIT: the reported exit completes the reservation.
        try (var reservation = request.get(5, TimeUnit.SECONDS);
             var sibling = LinuxDocumentServers.reserve("app:10100:/library-2/instances/one")) {
            assertThrows(IOException.class, () -> LinuxDocumentServers.reserve(store));
            assertThrows(IOException.class, () -> helpers.browse(store));
        }
        try (var one = LinuxDocumentServers.reserve(store)) {
            assertThrows(IOException.class, () -> LinuxDocumentServers.reserve(library));
        }
    }

    @Test public void failedStartIsCancelledAtOnceAndMayBeRetried() throws Exception {
        String scope = "app:10100:/linux/instances/failed";
        var helpers = new Helpers();
        LinuxDocumentServers.Connector failing = server -> {
            helpers.connect(server);
            throw new IOException("File helper did not connect");
        };
        assertThrows(IOException.class, () -> LinuxDocumentServers.call(home(scope), failing, files -> null));
        assertEquals(helpers.started, helpers.cancelled);
        helpers.browse(scope);
        assertEquals(2, helpers.started.size());
        helpers.started.forEach(server -> server.exited(""));
        LinuxDocumentServers.reserve(scope).close();
    }
}
