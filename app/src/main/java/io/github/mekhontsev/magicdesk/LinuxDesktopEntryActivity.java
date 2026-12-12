package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Opens a Linux whole desktop full-screen from its home-screen shortcut, on the display that
 * shows the home screen.
 *
 * <p>Each shortcut names one guest desktop entry. The launch is the shared Linux graphics
 * launch, as on a display connection: it needs neither Desktop nor HOME nor the privileged
 * service, and a running desktop of that entry shows here instead of starting again. The entry
 * stays in front until the launch is requested, so it starts from the foreground.
 */
public final class LinuxDesktopEntryActivity extends Activity {
    static final String ACTION_OPEN = BuildConfig.APPLICATION_ID + ".action.OPEN_LINUX_DESKTOP";
    static final String EXTRA_ENTRY = "entry";
    static final String EXTRA_NAME = "name";
    private static final String TAG = "MagicDeskLinuxEntry";

    @Override
    protected void onCreate(final Bundle state) {
        super.onCreate(state);
        final Intent intent = getIntent();
        final String entry = intent.getStringExtra(EXTRA_ENTRY);
        // A recreated entry must not replay a launch that was already requested.
        if (state != null || !ACTION_OPEN.equals(intent.getAction()) || entry == null || entry.isEmpty()) {
            finish();
            return;
        }
        final String name = intent.getStringExtra(EXTRA_NAME);
        final Context context = getApplicationContext();
        final Display display = getDisplay();
        final int displayId = display == null ? Display.DEFAULT_DISPLAY : display.getDisplayId();
        toast(context, getString(R.string.linux_desktop_opening, name == null || name.isEmpty() ? entry : name));
        MagicDeskRuntime.startTools(this);
        // The guest catalog is read off the UI thread.
        TaskCommandQueue.execute(() -> LinuxDesktopDisplayLaunch.start(context, entry, displayId, error -> {
            if (error != null) {
                final String reason = ShellAccess.usefulMessage(error);
                Log.i(TAG, "Linux desktop " + entry + " not opened: " + reason);
                toast(context, context.getString(R.string.linux_desktop_failed, reason));
            }
            runOnUiThread(this::finish);
        }));
    }

    /** The home-screen shortcut that opens {@code entry}, a guest whole-desktop entry named {@code name}. */
    static ShortcutInfo shortcut(final Context context, final String entry, final String name) {
        final Intent intent = new Intent(ACTION_OPEN).setClass(context, LinuxDesktopEntryActivity.class)
                .putExtra(EXTRA_ENTRY, entry).putExtra(EXTRA_NAME, name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        return new ShortcutInfo.Builder(context, shortcutId(entry))
                .setShortLabel(name)
                .setLongLabel(context.getString(R.string.linux_desktop_shortcut_long_label, name))
                .setIcon(Icon.createWithResource(context, R.drawable.ic_shortcut_linux_desktop))
                .setIntent(intent)
                .build();
    }

    /** One shortcut per entry: pinning the same desktop again updates it. */
    static String shortcutId(final String entry) {
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256").digest(entry.getBytes(StandardCharsets.UTF_8));
            return "linux-desktop-" + HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Asks the default launcher to place the shortcut on its home screen; false when it cannot. */
    static boolean requestPinnedShortcut(final Context context, final String entry, final String name) {
        final ShortcutManager shortcuts = context.getSystemService(ShortcutManager.class);
        if (shortcuts == null || !shortcuts.isRequestPinShortcutSupported()) return false;
        try {
            return shortcuts.requestPinShortcut(shortcut(context, entry, name), null);
        } catch (RuntimeException error) {
            Log.w(TAG, "could not request the Linux desktop shortcut", error);
            return false;
        }
    }

    private static void toast(final Context context, final String text) {
        new android.os.Handler(android.os.Looper.getMainLooper())
                .post(() -> Toast.makeText(context, text, Toast.LENGTH_SHORT).show());
    }
}
