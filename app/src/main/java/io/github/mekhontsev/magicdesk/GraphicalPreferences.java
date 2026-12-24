package io.github.mekhontsev.magicdesk;

import android.content.Context;
import io.github.mekhontsev.magicdesk.hosted.HostedRenderer;

/** Defaults for new graphical sessions, independent of executor and Desktop. */
final class GraphicalPreferences {
    private GraphicalPreferences() { }

    /** Whether Linux desktops may ask to show Android applications. Off until the user turns it on. */
    static boolean androidWindows(Context context) {
        return context.getSharedPreferences("graphics", Context.MODE_PRIVATE).getBoolean("android-windows", false);
    }

    /** New Linux desktops follow the setting; turning it off also ends requests from running ones. */
    static void setAndroidWindows(Context context, boolean enabled) {
        context.getSharedPreferences("graphics", Context.MODE_PRIVATE).edit()
                .putBoolean("android-windows", enabled).apply();
        if (!enabled) AndroidWindowService.revokeAll();
    }

    /** A second choice: an allowed desktop can also list every application without asking. */
    static boolean androidMenu(Context context) {
        return androidWindows(context) && context.getSharedPreferences("graphics", Context.MODE_PRIVATE)
                .getBoolean("android-menu", false);
    }

    static void setAndroidMenu(Context context, boolean enabled) {
        context.getSharedPreferences("graphics", Context.MODE_PRIVATE).edit()
                .putBoolean("android-menu", enabled).apply();
    }

    static boolean venus(Context context) {
        return "venus".equals(context.getSharedPreferences("graphics", Context.MODE_PRIVATE)
                .getString("shroot-driver", "distribution"));
    }

    static void setVenus(Context context, boolean enabled) {
        context.getSharedPreferences("graphics", Context.MODE_PRIVATE).edit()
                .putString("shroot-driver", enabled ? "venus" : "distribution").apply();
    }

    static HostedRenderer renderer(Context context) {
        return HostedRenderer.fromId(context.getSharedPreferences("graphics", Context.MODE_PRIVATE)
                .getString("renderer", HostedRenderer.AUTOMATIC.id));
    }

    static void setRenderer(Context context, HostedRenderer renderer) {
        context.getSharedPreferences("graphics", Context.MODE_PRIVATE).edit()
                .putString("renderer", renderer.id).apply();
    }

    static int rendererLabel(HostedRenderer renderer) {
        return switch (renderer) {
            case AUTOMATIC -> R.string.graphics_renderer_automatic;
            case SYSTEM_DRIVER -> R.string.graphics_renderer_system_driver;
            case BUNDLED_TURNIP -> R.string.graphics_renderer_bundled_turnip;
            case SOFTWARE -> R.string.graphics_renderer_software;
        };
    }
}
