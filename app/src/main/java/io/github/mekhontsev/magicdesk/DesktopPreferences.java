package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DesktopPreferences {
    static final int SYSTEM_DESKTOP_DPI = 0;
    static final int DEFAULT_DESKTOP_DPI = 192;

    private DesktopPreferences() {
    }

    static List<AppReference> taskbarApps() {
        return DesktopStateStore.read(state -> new ArrayList<>(state.taskbarApps),
                new ArrayList<>());
    }

    /** Launch recipes of the pinned hosted applications, by recipe key. */
    static Map<String, RecentApplicationStore.Entry> taskbarRecipes() {
        return DesktopStateStore.read(state -> new LinkedHashMap<>(state.taskbarRecipes),
                new LinkedHashMap<>());
    }

    /** The launch recipe of a pinned hosted application, or null when it is not pinned. */
    static RecentApplicationStore.Entry taskbarRecipe(final AppReference app) {
        if (app == null || app.hostedRecipe.isEmpty()) {
            return null;
        }
        return DesktopStateStore.read(state -> state.taskbarApps.contains(app)
                ? state.taskbarRecipes.get(app.hostedRecipe) : null, null);
    }

    static void saveTaskbarApps(final Collection<AppReference> apps) {
        saveTaskbarApps(apps, List.of());
    }

    /**
     * Saves the pinned applications. A hosted application is pinned with its launch recipe, which
     * is either among {@code recipes} or already retained; one without a recipe is not pinned.
     */
    static boolean saveTaskbarApps(final Collection<AppReference> apps,
            final Collection<RecentApplicationStore.Entry> recipes) {
        return DesktopStateStore.update(state -> {
            final Map<String, RecentApplicationStore.Entry> available =
                    new LinkedHashMap<>(state.taskbarRecipes);
            for (final RecentApplicationStore.Entry recipe : recipes) {
                available.put(recipe.key(), recipe);
            }
            final List<AppReference> stored = new ArrayList<>();
            final Map<String, RecentApplicationStore.Entry> retained = new LinkedHashMap<>();
            if (apps != null) {
                for (final AppReference app : apps) {
                    if (app == null || stored.contains(app)) {
                        continue;
                    }
                    if (app.hostedRecipe.isEmpty()) {
                        if (BuiltInDesktopAppCatalog.isPinnable(app.launchTarget())) {
                            stored.add(app);
                        }
                    } else if (available.containsKey(app.hostedRecipe)) {
                        stored.add(app);
                        retained.put(app.hostedRecipe, available.get(app.hostedRecipe));
                    }
                }
            }
            state.taskbarApps.clear();
            state.taskbarApps.addAll(stored);
            // Unpinning an application also forgets its recipe.
            state.taskbarRecipes.clear();
            state.taskbarRecipes.putAll(retained);
        });
    }

}
