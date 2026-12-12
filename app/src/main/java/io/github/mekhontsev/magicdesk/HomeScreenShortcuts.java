package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.util.Log;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;

/**
 * Requests home-screen shortcuts from the default launcher.
 *
 * <p>A launcher may drop a pinned icon (for example when the app is updated) while Android
 * still records the shortcut as pinned, and some launchers then ignore a request for that
 * identifier, so adding the entry again would do nothing. A request therefore uses the first
 * identifier that is not already pinned; each one opens the same target.
 */
final class HomeScreenShortcuts {
    private static final String TAG = "MagicDeskShortcuts";

    private HomeScreenShortcuts() {}

    /** Asks the launcher to place the shortcut built for an identifier; false when it cannot. */
    static boolean requestPin(final Context context, final String baseId,
            final Function<String, ShortcutInfo> shortcut) {
        final ShortcutManager shortcuts = context.getSystemService(ShortcutManager.class);
        if (shortcuts == null || !shortcuts.isRequestPinShortcutSupported()) return false;
        try {
            final Set<String> pinned = new HashSet<>();
            for (final ShortcutInfo info : shortcuts.getPinnedShortcuts()) pinned.add(info.getId());
            return shortcuts.requestPinShortcut(shortcut.apply(unpinnedId(baseId, pinned)), null);
        } catch (RuntimeException error) {
            Log.w(TAG, "could not request the shortcut " + baseId, error);
            return false;
        }
    }

    /** {@code baseId}, or the first numbered variant of it that is not pinned. */
    static String unpinnedId(final String baseId, final Set<String> pinned) {
        if (!pinned.contains(baseId)) return baseId;
        for (int n = 2; ; n++) {
            final String id = baseId + "-" + n;
            if (!pinned.contains(id)) return id;
        }
    }
}
