package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.LinuxHomeProvider.Home;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import io.github.mekhontsev.magicdesk.hosted.GuestFileBridge;
import java.io.Closeable;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * File servers inside Linux environments for {@link LinuxHomeProvider}: one guest file
 * helper per environment, started on first use with that environment's executor and user and
 * stopped after it has been idle, so an unused environment keeps no running launch.
 */
public final class LinuxDocumentServers {
    /** Idle lifetime of a server; the next request starts it again. */
    private static final long IDLE_MILLIS = 5 * 60_000;
    /** A helper leaves when its channel closes; one that does not is cancelled after this bound. */
    private static final long LEAVE_MILLIS = 5_000;
    private static final long RESERVE_SECONDS = 10;
    private static final class Main { static final Handler HANDLER = new Handler(Looper.getMainLooper()); }

    /** Guards the three collections below, which are keyed by {@link Home#scope}. */
    private static final Map<String, Server> SERVERS = new HashMap<>();
    /** Servers that accept no more requests, but whose helper still holds its shared store lock. */
    private static final Set<Server> LEAVING = new HashSet<>();
    private static final Map<Object, String> RESERVED = new HashMap<>();

    /**
     * Keeps this process's file helpers away from a store until the returned reservation closes.
     * Shroot refuses backup, removal and offline changes while any launch holds the store, so an
     * idle helper is retired first and Files cannot start another one meanwhile. A request in
     * progress keeps the store. A library's scope covers every store below it.
     */
    public static Closeable reserve(String scope) throws IOException {
        var token = new Object();
        List<Server> serving;
        synchronized (SERVERS) {
            for (String other : RESERVED.values())
                if (covers(other, scope) || covers(scope, other)) throw reserved();
            RESERVED.put(token, scope);
            serving = SERVERS.values().stream().filter(server -> covers(scope, server.environment.scope())).toList();
        }
        Closeable release = () -> { synchronized (SERVERS) { RESERVED.remove(token); } };
        try {
            for (Server server : serving) server.retire();
            awaitLeaving(scope);
            return release;
        } catch (IOException | RuntimeException | Error failure) {
            release.close();
            throw failure;
        }
    }

    private static boolean covers(String scope, String store) {
        return store.equals(scope) || store.startsWith(scope + "/");
    }

    private static IOException reserved() {
        return new IOException("Another operation is using this Linux environment exclusively");
    }

    private static void awaitLeaving(String scope) throws IOException {
        List<Server> leaving;
        synchronized (SERVERS) {
            leaving = LEAVING.stream().filter(server -> covers(scope, server.environment.scope())).toList();
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(RESERVE_SECONDS);
        try {
            for (Server server : leaving) {
                // EVENT_WAIT: helper exit releases its shared store lock; expiry fails the exclusive operation.
                if (!server.exited.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS))
                    throw new IOException("Linux file helper did not exit");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted closing Linux files", interrupted);
        }
    }

    interface Operation<T> { T run(GuestFileBridge files) throws IOException; }
    /** Starts the helper and assigns the server's channel, admission and command. */
    interface Connector { void connect(Server server) throws IOException; }

    /** Runs one operation against the environment's server, starting it when needed. */
    static <T> T call(Home environment, Operation<T> operation) throws IOException {
        return call(environment, LinuxDocumentServers::connect, operation);
    }

    static <T> T call(Home environment, Connector connector, Operation<T> operation) throws IOException {
        while (true) {
            final Server server;
            synchronized (SERVERS) {
                for (String scope : RESERVED.values()) if (covers(scope, environment.scope())) throw reserved();
                server = SERVERS.computeIfAbsent(environment.scope(), scope -> new Server(environment, connector));
            }
            GuestFileBridge files = server.acquire();
            // Retired between lookup and use; it has already left the map.
            if (files == null) continue;
            try { return operation.run(files); }
            finally { server.used(); }
        }
    }

    private static void connect(Server server) throws IOException {
        var execution = server.environment.backend().get();
        byte[] secret = new byte[32]; new java.security.SecureRandom().nextBytes(secret);
        String token = java.util.HexFormat.of().formatHex(secret);
        var channel = new GuestFileBridge("", token);
        server.files = channel;
        var socket = new ExecutorSocketEndpoint(execution.uid(), 10_000, execution.endpoints(),
                fd -> channel.offer(ParcelFileDescriptor.dup(fd.getFileDescriptor())), failure -> {
                    android.util.Log.w("MagicDeskLinuxDocuments", "File helper admission failed", failure);
                    channel.close();
                });
        server.admission = socket;
        server.command = execution.launcher().start(socket.name, token, server::exited);
        try { channel.awaitReady(); }
        catch (IOException failure) {
            String reason = server.exit;
            throw reason.isEmpty() ? failure : new IOException(reason.length() > 512 ? reason.substring(0, 512) : reason, failure);
        }
    }

    static final class Server {
        final Home environment;
        private final Connector connector;
        private final Runnable idle = this::expire, abandon = this::cancel;
        private final CountDownLatch exited = new CountDownLatch(1);
        volatile GuestFileBridge files;
        Closeable admission, command;
        private volatile String exit = "";
        private boolean started, retired;
        private int active;

        Server(Home environment, Connector connector) {
            this.environment = environment;
            this.connector = connector;
        }

        /** The channel for one request, or null once this server is retired. */
        private synchronized GuestFileBridge acquire() throws IOException {
            if (retired) return null;
            active++;
            Main.HANDLER.removeCallbacks(idle);
            if (started) return files;
            // A provider call carries its client's Binder identity; the server is ASL's own.
            long caller = android.os.Binder.clearCallingIdentity();
            try {
                connector.connect(this);
                started = true;
                return files;
            } catch (IOException | RuntimeException failure) {
                active--;
                stop();
                cancel();
                throw failure instanceof IOException io ? io : new IOException(failure.getMessage(), failure);
            } finally {
                android.os.Binder.restoreCallingIdentity(caller);
            }
        }

        private synchronized void used() {
            active--;
            if (retired || active > 0) return;
            // Not a wait: the release is cancelled by the next request.
            Main.HANDLER.postDelayed(idle, IDLE_MILLIS);
        }

        synchronized void expire() {
            if (!retired && active == 0) stop();
        }

        private synchronized void retire() throws IOException {
            if (active != 0) throw new IOException("Linux files are in use");
            stop();
        }

        /** Called once the helper process is gone, however it ended. */
        void exited(String reason) {
            exit = reason;
            exited.countDown();
            // Before the monitor: a start that awaits this channel holds it.
            close(files);
            synchronized (this) {
                stop();
                cancel();
            }
            synchronized (SERVERS) { LEAVING.remove(this); }
        }

        /** Closing the channel ends the helper. It keeps the store until its process has exited. */
        private synchronized void stop() {
            if (retired) return;
            retired = true;
            Main.HANDLER.removeCallbacks(idle);
            synchronized (SERVERS) {
                SERVERS.remove(environment.scope(), this);
                if (command != null && exited.getCount() != 0) LEAVING.add(this);
            }
            close(files);
            close(admission);
            // Not a wait: the helper's exit withdraws this cancellation.
            if (command != null) Main.HANDLER.postDelayed(abandon, LEAVE_MILLIS);
        }

        private synchronized void cancel() {
            Main.HANDLER.removeCallbacks(abandon);
            close(command);
            command = null;
        }

        private static void close(Closeable resource) {
            if (resource == null) return;
            try { resource.close(); } catch (IOException ignored) { }
        }
    }

    private LinuxDocumentServers() { }
}
