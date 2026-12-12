package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public final class AndroidStorageEnvironmentTest {
    @Test public void accessibleStorageAppearsAtSdcardUnderTheGuestRoot() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        final Path storage = Files.createTempDirectory("storage ' $(false)");
        try {
            // A mountpoint is created only under an existing guest parent; images lack /storage.
            final String path = storage.toString();
            assertEquals(List.of("--bind-create", path, "/sdcard", "original"), arguments(path));
        } finally {
            Files.delete(storage);
        }
    }

    @Test public void storageTheExecutorCannotReachIsNotShared() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        assertEquals(List.of("original"), arguments(null));
        assertEquals(List.of("original"), arguments(""));
        assertEquals(List.of("original"), arguments("/nonexistent/magicdesk-storage"));
    }

    @Test public void onlyAnExecutorWithAccessNamesTheStorage() {
        final Map<String, String> environment = new HashMap<>(Map.of(AndroidStorageEnvironment.ENV, "/inherited"));
        // The JVM has no all-files access, so the app identity neither inherits nor gains a name.
        AndroidStorageEnvironment.apply(environment, 10_046);
        assertFalse(environment.containsKey(AndroidStorageEnvironment.ENV));
        assertFalse(AndroidStorageEnvironment.accessible(10_046));
        assertTrue(AndroidStorageEnvironment.accessible(ShellAccess.SHELL_UID));
        assertTrue(AndroidStorageEnvironment.accessible(ShellAccess.ROOT_UID));
    }

    private static List<String> arguments(final String storage) throws Exception {
        final var builder = new ProcessBuilder("sh", "-c", "set -- original\n"
                + AndroidStorageEnvironment.shrootArguments() + FixtureCommand.PRINT_ARGUMENTS);
        builder.environment().remove(AndroidStorageEnvironment.ENV);
        if (storage != null) builder.environment().put(AndroidStorageEnvironment.ENV, storage);
        return FixtureCommand.arguments(FixtureCommand.output(builder, 0, 5000));
    }
}
