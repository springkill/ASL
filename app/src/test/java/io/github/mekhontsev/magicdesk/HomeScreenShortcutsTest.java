package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;

import java.util.Set;

import org.junit.Test;

public final class HomeScreenShortcutsTest {
    @Test
    public void anUnpinnedShortcutKeepsItsIdentifier() {
        assertEquals("linux-desktop-a", HomeScreenShortcuts.unpinnedId("linux-desktop-a", Set.of("other")));
    }

    @Test
    public void aShortcutTheLauncherStillRecordsAsPinnedIsRequestedUnderAFreshIdentifier() {
        assertEquals("phone_desktop-2", HomeScreenShortcuts.unpinnedId("phone_desktop", Set.of("phone_desktop")));
        assertEquals("phone_desktop-3", HomeScreenShortcuts.unpinnedId("phone_desktop",
                Set.of("phone_desktop", "phone_desktop-2", "phone_desktop-4")));
    }
}
