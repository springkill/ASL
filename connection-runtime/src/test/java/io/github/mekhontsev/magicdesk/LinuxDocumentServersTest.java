package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertThrows;

import java.io.IOException;
import org.junit.Test;

public final class LinuxDocumentServersTest {
    @Test public void backupExcludesOnlyItsOwnHomeAndNeverStartsAHelper() throws Exception {
        String key = "capsule:home";
        var home = new LinuxHomeProvider.Home(key, "Capsule", null, () -> {
            throw new AssertionError("A reserved home must not start a file helper");
        });
        try (var first = LinuxDocumentServers.reserveForArchive(key);
             var other = LinuxDocumentServers.reserveForArchive("app:other")) {
            assertThrows(IOException.class, () -> LinuxDocumentServers.reserveForArchive(key));
            assertThrows(IOException.class, () -> LinuxDocumentServers.call(home, files -> null));
        }
        try (var next = LinuxDocumentServers.reserveForArchive(key)) {
            assertThrows(IOException.class, () -> LinuxDocumentServers.reserveForArchive(key));
        }
    }

    @Test public void lateCleanupCannotReleaseAnotherBackup() throws Exception {
        String key = "shell:home";
        var old = LinuxDocumentServers.reserveForArchive(key);
        old.close();
        try (var active = LinuxDocumentServers.reserveForArchive(key)) {
            old.close();
            assertThrows(IOException.class, () -> LinuxDocumentServers.reserveForArchive(key));
        }
    }
}
