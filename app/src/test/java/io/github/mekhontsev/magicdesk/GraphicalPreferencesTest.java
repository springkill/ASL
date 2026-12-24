package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.nio.file.Files;
import java.nio.file.Path;

public final class GraphicalPreferencesTest {
    @Test public void settingIsAppPrivateAndCapturedValuesDoNotChange() throws Exception {
        String renderer = Files.readString(Path.of("../hosted-runtime/src/main/java/io/github/mekhontsev/magicdesk/hosted/HostedRenderer.java"))
                .replace("package io.github.mekhontsev.magicdesk.hosted;", "");
        RuntimeSourceFixture.verify(renderer + "static "
                + RuntimeSourceFixture.nestedClass("GraphicalPreferences", "GraphicalPreferences") + """
            static class R { static class string {
                static final int graphics_renderer_software = 1, graphics_renderer_automatic = 2,
                        graphics_renderer_system_driver = 3, graphics_renderer_bundled_turnip = 4;
            } }
            static class Context {
                static final int MODE_PRIVATE = 0;
                final Preferences preferences = new Preferences();
                Preferences getSharedPreferences(String name, int mode) {
                    check(name.equals("graphics") && mode == MODE_PRIVATE, "not app-private graphics settings");
                    return preferences;
                }
            }
            static class Preferences {
                final java.util.Map<String, String> values = new java.util.HashMap<>();
                String getString(String key, String fallback) { return values.getOrDefault(key, fallback); }
                boolean getBoolean(String key, boolean fallback) { return values.containsKey(key) ? values.get(key).equals("true") : fallback; }
                Preferences putBoolean(String key, boolean value) { return putString(key, Boolean.toString(value)); }
                Preferences edit() { return this; }
                Preferences putString(String key, String value) { values.put(key, value); return this; }
                void apply() { }
            }
            static class AndroidWindowService { static int revocations; static void revokeAll() { revocations++; } }
            public static void verify() {
                var context = new Context();
                check(!GraphicalPreferences.androidWindows(context), "Android windows are opt-in");
                GraphicalPreferences.setAndroidWindows(context, true);
                check(GraphicalPreferences.androidWindows(context) && AndroidWindowService.revocations == 0, "opt-in lost");
                GraphicalPreferences.setAndroidWindows(context, false);
                check(!GraphicalPreferences.androidWindows(context) && AndroidWindowService.revocations == 1,
                        "running desktops kept their windows");
                var first = GraphicalPreferences.renderer(context);
                check(first == HostedRenderer.AUTOMATIC && !first.softwareOnly(), "default renderer");
                check(!GraphicalPreferences.venus(context), "guest driver changed by default");
                check(!GraphicalPreferences.androidMenu(context), "app list exposed by default");
                GraphicalPreferences.setAndroidMenu(context, true);
                check(!GraphicalPreferences.androidMenu(context), "app list exposed without Android windows");
                GraphicalPreferences.setAndroidWindows(context, true);
                check(GraphicalPreferences.androidMenu(context), "app list choice lost");
                GraphicalPreferences.setVenus(context,true);
                check(GraphicalPreferences.venus(context) && first==GraphicalPreferences.renderer(context), "guest choice changed compositor");
                GraphicalPreferences.setRenderer(context, HostedRenderer.SOFTWARE);
                var second = GraphicalPreferences.renderer(context);
                check(second.softwareOnly() && !first.softwareOnly(), "existing capture changed");
                check(GraphicalPreferences.venus(context), "compositor changed guest choice");
                check(GraphicalPreferences.androidMenu(context), "graphics changes reset menu consent");
                check(context.preferences.values.get("renderer").equals("software"), "stable persisted id");
                GraphicalPreferences.setRenderer(context, HostedRenderer.AUTOMATIC);
                check(second.softwareOnly() && !GraphicalPreferences.renderer(context).softwareOnly(), "reset capture");
                check(HostedRenderer.fromId(second.id) == second, "server transport round trip");
                // Native MdgImportDriver values: automatic, system, Turnip.
                check(HostedRenderer.AUTOMATIC.importDriver() == 0 && HostedRenderer.SYSTEM_DRIVER.importDriver() == 1
                        && HostedRenderer.BUNDLED_TURNIP.importDriver() == 2, "import driver mapping");
                check(!HostedRenderer.SYSTEM_DRIVER.softwareOnly() && !HostedRenderer.BUNDLED_TURNIP.softwareOnly(), "GPU drivers");
                var labels = new java.util.HashSet<Integer>();
                for (var mode : HostedRenderer.values()) labels.add(GraphicalPreferences.rendererLabel(mode));
                check(labels.size() == HostedRenderer.values().length, "every renderer has its own label");
                for (var mode : HostedRenderer.values()) check(HostedRenderer.fromId(mode.id) == mode, "stable ids");
                try { HostedRenderer.fromId("invalid"); throw new AssertionError("silent fallback"); }
                catch (IllegalArgumentException expected) { }
            }
            """);
    }
}
