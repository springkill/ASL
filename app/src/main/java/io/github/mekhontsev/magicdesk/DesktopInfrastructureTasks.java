package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;

/** Identifies MagicDesk tasks that support the desktop but are not applications. */
final class DesktopInfrastructureTasks {
    private static final String PACKAGE = BuildConfig.APPLICATION_ID;
    // Class names come from the classes: the installed package may differ
    // from the Java namespace in a side-by-side build.
    private static final String CHROME = DesktopChromeActivity.class.getName();
    private static final String BACKSTOP = TaskAreaBackstopActivity.class.getName();
    private static final String HOME_PLACEHOLDER =
            PhoneHomePlaceholderActivity.class.getName();
    private static final String LAUNCHER_HOME = LauncherHomeActivity.class.getName();
    private static final String LAUNCHER_SECONDARY_HOME =
            LauncherSecondaryHomeActivity.class.getName();

    private DesktopInfrastructureTasks() {
    }

    static boolean isUiComponent(final ComponentName component) {
        return isClass(component, CHROME);
    }

    static boolean isUiComponentName(final String componentName) {
        return isClassName(componentName, CHROME);
    }

    static boolean isComponent(final ComponentName component) {
        return isUiComponent(component)
                || isClass(component, BACKSTOP)
                || isClass(component, HOME_PLACEHOLDER);
    }

    static boolean isComponentName(final String componentName) {
        return isUiComponentName(componentName)
                || isClassName(componentName, BACKSTOP)
                || isClassName(componentName, HOME_PLACEHOLDER);
    }

    static boolean isTask(final TaskRepository.TaskEntry task) {
        return task != null
                && BuildConfig.APPLICATION_ID.equals(task.packageName)
                && (isComponentName(task.componentName)
                        || isComponentName(task.topActivityName)
                        || isAuxiliaryHome(task.home, task.displayAreaFeatureId,
                                task.componentName, task.topActivityName));
    }

    static boolean isTask(final FrameworkTaskSnapshot task) {
        return task != null
                && BuildConfig.APPLICATION_ID.equals(task.packageName)
                && (isComponentName(task.componentName)
                        || isComponentName(task.topActivityName)
                        || isAuxiliaryHome(task.isHome(), task.displayAreaFeatureId,
                                task.componentName, task.topActivityName));
    }

    static boolean isAuxiliaryHome(final boolean home, final int areaFeatureId,
            final String componentName, final String topActivityName) {
        // A desktop host lives in the default workspace. System-created HOME
        // in another area is only a delegate, never an application boundary.
        return home
                && areaFeatureId > TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId()
                && (DesktopHostComponents.isHostComponentName(componentName)
                        || DesktopHostComponents.isHostComponentName(topActivityName)
                        || isRegularLauncher(componentName) || isRegularLauncher(topActivityName));
    }

    static boolean isRegularLauncher(String componentName) {
        return isClassName(componentName, LAUNCHER_HOME)
                || isClassName(componentName, LAUNCHER_SECONDARY_HOME);
    }

    private static boolean isClass(
            final ComponentName component,
            final String className) {
        return component != null
                && PACKAGE.equals(component.getPackageName())
                && className.equals(component.getClassName());
    }

    private static boolean isClassName(
            final String componentName,
            final String className) {
        return className.equals(DesktopHostComponents.ownClassName(componentName));
    }
}
