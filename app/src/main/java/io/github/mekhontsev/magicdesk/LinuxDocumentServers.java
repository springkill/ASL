package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import io.github.mekhontsev.magicdesk.hosted.GuestFileBridge;
import java.io.Closeable;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * File servers inside Linux environments for {@link LinuxDocumentsProvider}: one guest file
 * helper per environment, started on first use with that environment's executor and user and
 * stopped after it has been idle, so an unused environment keeps no running launch.
 */
final class LinuxDocumentServers {
    /** Idle lifetime of a server; the next request starts it again. */
    private static final long IDLE_MILLIS = 5 * 60_000;
    private static final String HELPER = GuestGraphicalConnection.HELPERS + "/libmagicdesk_guest_files.so";
    private static final class Main { static final Handler HANDLER = new Handler(Looper.getMainLooper()); }
    private static final Map<String, Server> SERVERS = new HashMap<>();

    interface Operation<T> { T run(GuestFileBridge files) throws IOException; }

    /** Runs one operation against the environment's server, starting it when needed. */
    static <T> T call(Context context, GuestEnvironmentCatalog.Entry environment, Operation<T> operation) throws IOException {
        final Server server;
        synchronized (SERVERS) {
            server = SERVERS.computeIfAbsent(key(environment), key -> new Server(context.getApplicationContext(), environment));
        }
        GuestFileBridge files = server.started();
        try { return operation.run(files); }
        finally { server.used(); }
    }

    static String key(GuestEnvironmentCatalog.Entry environment) {
        return environment.backend().wireName + ":" + environment.id();
    }

    /** The guest program that serves documents: the shared helper, mounted from the APK. */
    static String command(String store) {
        return "exec " + GuestLaunchPlan.TOOL + " exec " + ShellCommandLine.quote(store)
                + GuestGraphicalConnection.mountHelpers("\"${MAGICDESK_GUEST_LIBRARIES:?Missing helpers}\"")
                + " --env \"MAGICDESK_GUEST_FILES_SOCKET=$MAGICDESK_GUEST_FILES_SOCKET\""
                + " --env \"MAGICDESK_GUEST_FILES_TOKEN=$MAGICDESK_GUEST_FILES_TOKEN\""
                + " -- " + ShellCommandLine.quote(HELPER) + " --documents";
    }

    private static final class Server {
        private final Context context;
        private final GuestEnvironmentCatalog.Entry environment;
        private final Runnable idle = this::idle;
        private GuestFileBridge files;
        private Closeable admission, command;
        private volatile String exit = "";
        private int active;

        Server(Context context, GuestEnvironmentCatalog.Entry environment) {
            this.context = context; this.environment = environment;
        }

        synchronized GuestFileBridge started() throws IOException {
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
                throw failure instanceof IOException io ? io : new IOException(ShellAccess.usefulMessage(failure), failure);
            } finally {
                android.os.Binder.restoreCallingIdentity(caller);
            }
        }

        private GuestFileBridge start() throws IOException {
            if (environment.backend() == DesktopExecBackend.TERMUX)
                throw new IOException("Termux environments are not shared as documents");
            var execution = new CommandExecution(context, environment.backend());
            byte[] secret = new byte[32]; new java.security.SecureRandom().nextBytes(secret);
            String token = java.util.HexFormat.of().formatHex(secret);
            var channel = new GuestFileBridge("", token);
            files = channel;
            var socket = new ExecutorSocketEndpoint(execution.uid, 10_000, execution.endpointFactory(),
                    fd -> channel.offer(ParcelFileDescriptor.dup(fd.getFileDescriptor())), failure -> {
                        android.util.Log.w("MagicDeskLinuxDocuments", "File helper admission failed", failure);
                        channel.close();
                    });
            admission = socket;
            String script = "export MAGICDESK_GUEST_FILES_SOCKET=" + ShellCommandLine.quote(socket.name)
                    + " MAGICDESK_GUEST_FILES_TOKEN=" + ShellCommandLine.quote(token) + "\n" + command(environment.store());
            command = execution.start(script, execution.home, "Linux documents", null, (status, output, failure) -> {
                exit = failure != null ? ShellAccess.usefulMessage(failure) : output.strip();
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
            if (active == 0) stop();
        }

        private void ended(GuestFileBridge channel) {
            channel.close();
            synchronized (this) { if (files == channel) stop(); }
        }

        private synchronized void stop() {
            Main.HANDLER.removeCallbacks(idle);
            var stopped = files;
            files = null;
            if (stopped != null) stopped.close();
            close(admission); admission = null;
            close(command); command = null;
            synchronized (SERVERS) { SERVERS.remove(key(environment), this); }
        }

        private static void close(Closeable resource) {
            if (resource == null) return;
            try { resource.close(); } catch (IOException ignored) { }
        }
    }

    private LinuxDocumentServers() { }
}
