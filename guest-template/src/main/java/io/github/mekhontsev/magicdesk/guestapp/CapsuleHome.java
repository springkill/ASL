package io.github.mekhontsev.magicdesk.guestapp;

import io.github.mekhontsev.magicdesk.LinuxHomeProvider;
import io.github.mekhontsev.magicdesk.UnixSocketEndpoint;
import io.github.mekhontsev.magicdesk.documents.FolderMounts;
import java.io.File;
import java.nio.file.Files;
import java.util.List;

/** An installed Capsule has one home, owned and served by this APK's UID. */
public final class CapsuleHome extends LinuxHomeProvider {
    private static final String KEY = "capsule:home";

    @Override protected List<Home> homes(boolean cached) {
        var app = getContext();
        if (!Files.isDirectory(EnvironmentCommand.store(app))) return List.of();
        String label = app.getApplicationInfo().loadLabel(app.getPackageManager()).toString();
        return List.of(new Home(KEY, FolderMounts.INDEPENDENT, label, null, this::backend));
    }

    private Backend backend() {
        var app = getContext();
        return new Backend(android.os.Process.myUid(),
                (name, uid, timeout, receiver) -> new UnixSocketEndpoint(
                        name, uid, timeout, receiver, app.getCacheDir().toPath()),
                (socket, token, exited) -> {
                    // Serve the installed home without attaching the terminal's incoming folder mounts.
                    var process = EnvironmentCommand.command(app, "exec", EnvironmentCommand.store(app).toString(),
                            "--cwd", "/", "--bind-ro-create", app.getApplicationInfo().nativeLibraryDir, "/tmp/magicdesk-helpers",
                            "--env", "MAGICDESK_GUEST_FILES_SOCKET=" + socket,
                            "--env", "MAGICDESK_GUEST_FILES_TOKEN=" + token,
                            "--", "/tmp/magicdesk-helpers/libmagicdesk_guest_files.so", "--documents")
                            .redirectInput(new File("/dev/null")).redirectErrorStream(true)
                            .redirectOutput(new File("/dev/null")).start();
                    new Thread(() -> {
                        try {
                            // EVENT_WAIT: the helper exits when its file channel closes or its owner stops it.
                            int status = process.waitFor();
                            exited.accept(status == 0 ? "" : "Linux file helper exited with status " + status);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            process.destroy();
                            exited.accept("Linux file helper interrupted");
                        }
                    }, "Capsule-home").start();
                    return process::destroy;
                });
    }
}
