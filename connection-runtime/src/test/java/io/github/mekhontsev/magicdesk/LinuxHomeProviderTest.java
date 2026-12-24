package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;

import java.io.FileNotFoundException;
import java.util.List;
import org.junit.Test;

public final class LinuxHomeProviderTest {
    private static final String A = "app:2f0c6b2e-3a51-4a59-8c1f-2d8c1b9e0a11", B = "app:9b0c6b2e-3a51-4a59-8c1f-2d8c1b9e0a11";

    @Test public void documentsResolveToTheirExecutorAndStoreIncludingNewHomes() throws Exception {
        var first = new LinuxHomeProvider.Home(A, "app:10100:/linux/instances/one", "Work", null, null);
        var added = new LinuxHomeProvider.Home(B, "app:10100:/linux/instances/two", "Work", null, null);
        var provider = new LinuxHomeProvider() {
            @Override protected List<Home> homes(boolean cached) { return cached ? List.of(first) : List.of(first, added); }
        };
        assertTrue(provider.owns(first.scope(), A + ":~/Projects"));
        assertFalse(provider.owns("shell:2000:/linux/instances/one", A + ":~"));
        assertFalse(provider.owns(first.scope(), B + ":~"));
        assertTrue(provider.owns(added.scope(), B + ":/etc"));
        assertThrows(FileNotFoundException.class, () -> provider.owns(first.scope(), "app:gone:~"));
    }
}
