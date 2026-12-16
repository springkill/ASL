package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.LinuxHomeProvider.Home;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import io.github.mekhontsev.magicdesk.hosted.GuestFileBridge;
import java.io.Closeable;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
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
    private static final class Main { static final Handler HANDLER = new Handler(Looper.getMainLooper()); }
    private static final Map<String, Server> SERVERS = new HashMap<>();

    private static final Map<String, Object> ARCHIVES = new HashMap<>();

    /** A backup needs exclusive access to the store. Only retire an idle helper,
     * and prevent a Files refresh from reopening this home during the backup. */
    public static Closeable reserveForArchive(String key) throws IOException {
        var token = new Object();
        Server server;
        synchronized (SERVERS) {
            if (ARCHIVES.putIfAbsent(key, token) != null) throw new IOException("Linux backup in progress");
            server = SERVERS.get(key);
        }
        Closeable release = () -> { synchronized (SERVERS) { ARCHIVES.remove(key, token); } };
        try {
            if (server != null) server.retire();
            return release;
        } catch (IOException | RuntimeException | Error failure) {
            release.close();
            throw failure;
        }
    }

    interface Operation<T> { T run(GuestFileBridge files) throws IOException; }

    /** Runs one operation against the environment's server, starting it when needed. */
    static <T> T call(Home environment, Operation<T> operation) throws IOException {
        final Server server;
        synchronized (SERVERS) {
            if (ARCHIVES.containsKey(environment.key())) throw new IOException("Linux backup in progress");
            server = SERVERS.computeIfAbsent(environment.key(), key -> new Server(environment));
        }
        GuestFileBridge files = server.started();
        try { return operation.run(files); }
        finally { server.used(); }
    }

    private static final class Server {
        private final Home environment;
        private final Runnable idle = this::idle;
        private GuestFileBridge files;
        private Closeable admission, command;
        private volatile String exit = "";
        private final CountDownLatch exited = new CountDownLatch(1);
        private boolean retired;
        private int active;

        Server(Home environment) { this.environment = environment; }

        synchronized GuestFileBridge started() throws IOException {
            if (retired) throw new IOException("Linux file helper is stopping");
            active++;
            Main.HANDLER.removeCallbacks(idle);
            if (files != null) return files;
            // A provider call carries its client's Binder identity; the server is ASL's own.
            long caller = android.os.Binder.clearCallingIdentity();
            try {
                files = start();
                return files;
            } catch (IOException | RuntimeException failure) {
                active--;
                stop();
                throw failure instanceof IOException io ? io : new IOException(failure.getMessage(), failure);
            } finally {
                android.os.Binder.restoreCallingIdentity(caller);
            }
        }

        private GuestFileBridge start() throws IOException {
            var execution = environment.backend().get();
            byte[] secret = new byte[32]; new java.security.SecureRandom().nextBytes(secret);
            String token = java.util.HexFormat.of().formatHex(secret);
            var channel = new GuestFileBridge("", token);
            files = channel;
            var socket = new ExecutorSocketEndpoint(execution.uid(), 10_000, execution.endpoints(),
                    fd -> channel.offer(ParcelFileDescriptor.dup(fd.getFileDescriptor())), failure -> {
                        android.util.Log.w("MagicDeskLinuxDocuments", "File helper admission failed", failure);
                        channel.close();
                    });
            admission = socket;
            command = execution.launcher().start(socket.name, token, reason -> {
                exit = reason;
                exited.countDown();
                ended(channel);
            });
            try { channel.awaitReady(); }
            catch (IOException failure) {
                String reason = exit;
                throw reason.isEmpty() ? failure : new IOException(reason.length() > 512 ? reason.substring(0, 512) : reason, failure);
            }
            return channel;
        }

        synchronized void used() {
            active--;
            if (files == null || active > 0) return;
            // Not a wait: the release is cancelled by the next request.
            Main.HANDLER.postDelayed(idle, IDLE_MILLIS);
        }

        private synchronized void idle() {
            if (!retired && active == 0) stop();
        }

        private void retire() throws IOException {
            synchronized (this) {
                if (active != 0) throw new IOException("Linux files are in use");
                retired = true;
                if (files == null) {
                    synchronized (SERVERS) { SERVERS.remove(environment.key(), this); }
                    return;
                }
                Main.HANDLER.removeCallbacks(idle);
                files.close();
            }
            try {
                // EVENT_WAIT: the helper's exit releases its store lock. Timeout fails the backup.
                if (!exited.await(10, TimeUnit.SECONDS)) throw new IOException("Linux file helper did not exit");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted closing Linux files", interrupted);
            } finally {
                stop();
            }
        }

        private void ended(GuestFileBridge channel) {
            channel.close();
            synchronized (this) { if (files == channel) stop(); }
        }

        private synchronized void stop() {
            retired = true;
            Main.HANDLER.removeCallbacks(idle);
            var stopped = files;
            files = null;
            if (stopped != null) stopped.close();
            close(admission); admission = null;
            close(command); command = null;
            synchronized (SERVERS) { SERVERS.remove(environment.key(), this); }
        }

        private static void close(Closeable resource) {
            if (resource == null) return;
            try { resource.close(); } catch (IOException ignored) { }
        }
    }

    private LinuxDocumentServers() { }
}
