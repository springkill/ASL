package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import io.github.mekhontsev.magicdesk.hosted.GuestFileBridge;
import java.io.FileNotFoundException;
import org.junit.Test;

public final class LinuxDocumentsProviderTest {
    private static final String ENVIRONMENT = "app:2f0c6b2e-3a51-4a59-8c1f-2d8c1b9e0a11";

    @Test public void documentsAreGuestPathsInOneEnvironment() throws Exception {
        var home = LinuxDocumentsProvider.Id.parse(ENVIRONMENT + ":~");
        var file = home.child("notes: one.txt");
        assertEquals(ENVIRONMENT + ":~/notes: one.txt", file.toString());
        assertEquals(file, LinuxDocumentsProvider.Id.parse(file.toString()));
        assertEquals("notes: one.txt", file.name());
        assertEquals(home, file.parent());
        assertEquals(ENVIRONMENT + ":/", LinuxDocumentsProvider.Id.parse(ENVIRONMENT + ":/etc").parent().toString());
        assertEquals(ENVIRONMENT + ":/etc", LinuxDocumentsProvider.Id.parse(ENVIRONMENT + ":/").child("etc").toString());
        assertTrue(home.contains(file));
        assertFalse(file.contains(home));
        assertFalse(LinuxDocumentsProvider.Id.parse(ENVIRONMENT + ":~/note").contains(file));
        assertFalse(LinuxDocumentsProvider.Id.parse("shell:2f0c6b2e-3a51-4a59-8c1f-2d8c1b9e0a11:~").contains(file));
    }

    @Test public void capsuleSelectionsStayWithinTheChosenSubdirectory() throws Exception {
        var home = LinuxHomeProvider.Id.parse("capsule:home:~");
        var project = home.child("Projects");
        var file = project.child("资料:1.txt");
        assertTrue(project.contains(LinuxHomeProvider.Id.parse(file.toString())));
        assertFalse(project.contains(home));
        assertFalse(project.contains(home.child("Projects-old")));
        assertFalse(project.contains(home.child("private-note")));
        assertFalse(project.contains(LinuxHomeProvider.Id.parse(ENVIRONMENT + ":~/Projects")));
        for (String child : new String[]{"", ".", "..", "../other", "a//b", "a/../b", "a\0b"})
            assertThrows(FileNotFoundException.class, () -> LinuxHomeProvider.Id.parse(project + "/" + child));
    }

    @Test public void malformedDocumentsAndNamesAreRejected() {
        for (String id : new String[] {"", "app", ENVIRONMENT, ENVIRONMENT + ":relative", ENVIRONMENT + ":~user"})
            assertThrows(id, FileNotFoundException.class, () -> LinuxDocumentsProvider.Id.parse(id));
        for (String name : new String[] {"", ".", "..", "a/b", "nul\0"})
            assertThrows(name, FileNotFoundException.class, () -> LinuxDocumentsProvider.Id.parse(ENVIRONMENT + ":~").child(name));
    }

    @Test public void androidOpenModesKeepTheirTruncationAndAppend() throws Exception {
        assertEquals(GuestFileBridge.READ, LinuxDocumentsProvider.openMode("r"));
        assertEquals(GuestFileBridge.WRITE_TRUNCATE, LinuxDocumentsProvider.openMode("w"));
        assertEquals(GuestFileBridge.WRITE_TRUNCATE, LinuxDocumentsProvider.openMode("wt"));
        assertEquals(GuestFileBridge.WRITE_APPEND, LinuxDocumentsProvider.openMode("wa"));
        assertEquals(GuestFileBridge.READ_WRITE, LinuxDocumentsProvider.openMode("rw"));
        assertEquals(GuestFileBridge.READ_WRITE_TRUNCATE, LinuxDocumentsProvider.openMode("rwt"));
        assertThrows(FileNotFoundException.class, () -> LinuxDocumentsProvider.openMode("x"));
    }

    @Test public void collidingNamesAreNumberedBeforeTheirExtension() {
        assertEquals("photo (2).jpg", LinuxDocumentsProvider.numbered("photo.jpg", 2, false));
        assertEquals("archive.tar (3).gz", LinuxDocumentsProvider.numbered("archive.tar.gz", 3, false));
        assertEquals("v1.2 (2)", LinuxDocumentsProvider.numbered("v1.2", 2, true));
        assertEquals(".profile (2)", LinuxDocumentsProvider.numbered(".profile", 2, false));
    }

    @Test public void theServerRunsTheMountedHelperInsideTheEnvironment() {
        String command = LinuxDocumentsProvider.command("/data/linux/it's");
        assertTrue(command, command.startsWith("exec shroot exec '/data/linux/it'\"'\"'s' --bind-ro-create "));
        assertTrue(command, command.endsWith(" -- '/tmp/magicdesk-helpers/libmagicdesk_guest_files.so' --documents"));
        assertTrue(command, command.contains("--env \"MAGICDESK_GUEST_FILES_TOKEN=$MAGICDESK_GUEST_FILES_TOKEN\""));
    }
}
