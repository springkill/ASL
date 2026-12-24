package io.github.mekhontsev.magicdesk.guestapp;

import io.github.mekhontsev.magicdesk.LinuxConnectionContract;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

final class EnvironmentCommand {
    static Path store(android.content.Context app) { return app.getDataDir().toPath().resolve("linux"); }

    static ProcessBuilder command(android.content.Context app, String... arguments) throws IOException {
        String nativeDir=app.getApplicationInfo().nativeLibraryDir;
        var words=new java.util.ArrayList<String>();
        words.add(nativeDir+"/libshroot_cli.so");
        words.addAll(java.util.List.of("--parent-pid",Integer.toString(android.os.Process.myPid())));
        words.addAll(java.util.List.of(arguments));
        return environment(app, new ProcessBuilder(words));
    }
    static ProcessBuilder environment(android.content.Context app, ProcessBuilder builder) throws IOException {
        Path temp=Files.createDirectories(app.getCacheDir().toPath().resolve("tmp"));
        builder.directory(app.getDataDir());
        builder.environment().remove("LD_PRELOAD"); builder.environment().remove("LD_LIBRARY_PATH");
        builder.environment().put("HOME",app.getDataDir().toString());
        builder.environment().put("TMPDIR",temp.toString());
        builder.environment().put("PATH","/system/bin");
        builder.environment().put("TERM","xterm-256color");
        builder.environment().put("COLORTERM","truecolor");
        return builder;
    }

    /** Guest command of a terminal with session services; empty keeps the ordinary login shell. */
    static List<String> login(HostConnection.Grant grant) {
        if (!grant.scoped()) return List.of();
        String helper = grant.automation() || grant.internet() ? LinuxConnectionContract.SESSION_HELPER + " --connected-login " : "";
        if (!grant.windows()) return List.of("/bin/sh", "-c", "exec " + helper + "\"$SHELL\" -l");

        // The credential stays in its private file: command lines are visible to every process of the guest.
        String protocol = grant.graphicsProtocol();
        return List.of("/bin/sh", "-c", "IFS= read -r MAGICDESK_WINDOW_TOKEN < " + LinuxConnectionContract.CREDENTIALS + "/"
                + LinuxConnectionContract.WINDOW_TOKEN_FILE + " || exit 1; "
                + "export MAGICDESK_WINDOW_TOKEN MAGICDESK_WINDOW_SOCKET=" + LinuxConnectionContract.WINDOW_SOCKET
                + " MAGICDESK_ANDROID=" + LinuxConnectionContract.HELPERS + "/" + LinuxConnectionContract.windowHelper(protocol)
                + "; exec " + LinuxConnectionContract.HELPERS + "/libmagicdesk_guest_files.so --session " + protocol
                + " -- --login " + helper + "\"$SHELL\"");
    }

    static String terminal(String runtime, String store, List<String> connections) {
        // mksh is the PTY child. Its parent is the relay, not the Android service.
        StringBuilder command = new StringBuilder("exec ").append(quote(runtime))
                .append(" --parent-pid \"$PPID\" login ").append(quote(store));
        for (String argument : connections) command.append(' ').append(quote(argument));
        return command.toString();
    }

    private static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }
    private EnvironmentCommand() { }
}
