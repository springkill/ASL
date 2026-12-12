package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.hardware.display.DeviceProductInfo;
import android.view.Display;

import java.util.HashMap;
import java.util.Map;

/**
 * The scale, in 120ths, that a whole Linux desktop's user chose for a display in the desktop's
 * own display settings. Every later whole Linux desktop shown on that display starts with it.
 *
 * <p>A display is known by the product identity in its EDID, which public APIs expose without
 * the privileged service; two monitors of one model share a scale. A display without that
 * identity keeps a chosen scale only while the app process runs. Scales are app-private
 * preferences, independent of Desktop and of the display profiles kept for it.
 */
final class LinuxDisplayScales {
    static final int MIN = 60;
    static final int MAX = 480;
    private static final String PREFERENCES = "linux_display_scales";
    /** Main thread. Chosen scales of displays without a product identity, by display ID. */
    private static final Map<Integer, Integer> sUnidentified = new HashMap<>();

    private LinuxDisplayScales() { }

    /** Main thread. The chosen scale of {@code display}, or null for the automatic one. */
    static Float load(Context context, Display display) {
        if (display == null) return null;
        final String key = key(display);
        final int scale = key == null ? sUnidentified.getOrDefault(display.getDisplayId(), 0)
                : context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getInt(key, 0);
        return scale > 0 ? clamp(scale) / 120f : null;
    }

    /** Main thread. Keeps {@code scale}, in 120ths, for {@code display}. */
    static void save(Context context, Display display, int scale) {
        final int stored = clamp(scale);
        final String key = key(display);
        if (key == null) sUnidentified.put(display.getDisplayId(), stored);
        else context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putInt(key, stored).apply();
    }

    /** Main thread. A disconnected display without a product identity forgets its scale. */
    static void removed(int displayId) {
        sUnidentified.remove(displayId);
    }

    static int clamp(int scale) {
        return Math.max(MIN, Math.min(MAX, scale));
    }

    private static String key(Display display) {
        final DeviceProductInfo product = display.getDeviceProductInfo();
        return product == null ? null : key(product.getManufacturerPnpId(), product.getProductId(), product.getName());
    }

    /** A product identity's key, or null when the EDID names no manufacturer and product. */
    static String key(String manufacturer, String product, String name) {
        if (manufacturer == null || manufacturer.isBlank() || product == null || product.isBlank()) return null;
        return "edid:" + manufacturer.trim() + ":" + product.trim() + ":" + (name == null ? "" : name.trim());
    }
}
