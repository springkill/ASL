package io.github.mekhontsev.magicdesk;

import android.os.Environment;

import java.util.Map;

/**
 * The phone's shared storage, live in every Shroot launch whose executor can access all of it:
 * the Shell identity, or the app's own identity with all-files access. A Linux program sees the
 * storage at {@code /sdcard}, the name Android also gives it. The mountpoint is created under the
 * guest root, which every image has; Android's {@code /storage/emulated/0} has no parent in a
 * Linux image.
 *
 * <p>The executor reads and writes the files itself; no copy and no document provider is
 * involved. Without that access Linux sees no shared storage; Android folders granted through
 * the document picker remain the scoped alternative.
 */
final class AndroidStorageEnvironment {
    static final String ENV = "MAGICDESK_ANDROID_STORAGE";
    static final String GUEST_ALIAS = "/sdcard";

    private AndroidStorageEnvironment() { }

    /** Names the storage in an executor's environment, or removes an inherited name. */
    static void apply(final Map<String, String> environment, final int uid) {
        environment.remove(ENV);
        final String storage = accessible(uid) ? storagePath() : null;
        if (storage != null && storage.startsWith("/")) environment.put(ENV, storage);
    }

    /** Whether an executor running as {@code uid} in this process can read and write all of the storage. */
    static boolean accessible(final int uid) {
        if (uid == ShellAccess.ROOT_UID || uid == ShellAccess.SHELL_UID) return true;
        try {
            return Environment.isExternalStorageManager();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static String storagePath() {
        try {
            return Environment.getExternalStorageDirectory().getAbsolutePath();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    static String shrootArguments() {
        return "if [ -n \"${" + ENV + "-}\" ] && [ -d \"$" + ENV + "\" ]; then\n"
                + "  set -- --bind-create \"$" + ENV + "\" " + GUEST_ALIAS + " \"$@\"\nfi\n";
    }
}
