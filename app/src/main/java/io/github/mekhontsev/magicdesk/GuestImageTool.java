package io.github.mekhontsev.magicdesk;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Out-of-process native CLI; ART owns only Android-side presentation and cancellation. */
final class GuestImageTool implements GuestEnvironmentLibrary.Images {
    private static final String BRIDGE_ENV = "MAGICDESK_COMMAND_BRIDGE";
    private final Path executable;

    GuestImageTool(Path bundle) {
        executable = bundle.resolve("libshroot_cli.so");
    }

    /**
     * The path whose lock this native command takes exclusively, as the Linux catalog names it, or
     * null when it takes none. Shroot still receives the original arguments, validates them and
     * owns the lock; a path that cannot be determined is left for it to report.
     */
    static String exclusiveStore(String library, String operation, String target,
            GuestEnvironmentLibrary.Images images) throws Exception {
        if (target.isEmpty()) return null;
        try {
            String path = switch (operation) {
                // The CLI takes a word without a slash as a name in the library.
                case "backup", "remove", "resolver" -> target.contains("/") || target.equals(".") || target.equals("..")
                        ? target : images.invoke("--library", library, "path", target).stripTrailing();
                case "maintain", "relocate-library" -> target;
                default -> null;
            };
            return path == null ? null : Path.of(path).toRealPath().toString();
        } catch (java.io.IOException | java.nio.file.InvalidPathException unresolved) { return null; }
    }

    /** The store to announce to the running app, which releases its idle file helper first. */
    String exclusiveStore(String library, String operation, String target) throws Exception {
        if (System.getenv(MagicDeskCli.ENDPOINT_ENV) == null || System.getenv(BRIDGE_ENV) == null) return null;
        return exclusiveStore(library, operation, target, lookup -> {
            var command = new ArrayList<>(List.of(executable.toString()));
            command.addAll(List.of(lookup));
            // Its diagnostics would only repeat those of the operation itself.
            return GuestCommandReply.text(BoundedProcessRunner.runBinary(new ProcessBuilder(command).start(),
                    TimeUnit.SECONDS.toMillis(30), 8192, 8192), "path");
        });
    }

    @Override public String invoke(String... arguments) throws Exception {
        if (arguments.length == 0) throw new IllegalArgumentException("Missing guest image operation");
        int at = arguments[0].equals("--library") ? 2 : 0;
        String store = arguments.length < at + 2 ? null
                : exclusiveStore(at == 0 ? "" : arguments[1], arguments[at], arguments[at + 1]);
        var command = new ArrayList<String>();
        if (store != null) command.addAll(List.of(System.getenv(BRIDGE_ENV), "--store-access", store));
        command.addAll(List.of(executable.toString(), "--parent-pid", Integer.toString(android.os.Process.myPid())));
        command.addAll(List.of(arguments));
        // The CLI forwards termination to its image worker before the forced-exit bound.
        var result = BoundedProcessRunner.runAttached(new ProcessBuilder(command),
                TimeUnit.HOURS.toMillis(1), GuestCommandReply.JSON_LIMIT, TimeUnit.SECONDS.toMillis(5));
        String operation = arguments[0].equals("--library") && arguments.length >= 3
                ? arguments[2] + " in " + arguments[1] : arguments[0];
        return GuestCommandReply.text(result, operation);
    }
}
