package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;

/** Defines the concrete Activities that can own a desktop host task. */
final class DesktopHostComponents {
    /** The installed package; it may differ from the Java namespace in test or variant builds. */
    static final String PACKAGE_NAME = BuildConfig.APPLICATION_ID;
    static final String EXTERNAL_HOME_CLASS = DesktopActivity.class.getName();
    static final String PHONE_HOME_CLASS = PhoneHomeActivity.class.getName();
    static final String INDEPENDENT_CLASS = IndependentDesktopActivity.class.getName();

    private DesktopHostComponents() {
    }

    static boolean isHostComponent(final ComponentName component) {
        return component != null
                && PACKAGE_NAME.equals(component.getPackageName())
                && isHostClassName(component.getClassName());
    }

    static boolean isHostComponentName(final String componentName) {
        return hostActivityType(componentName) != 0;
    }

    static int hostActivityType(final String componentName) {
        final String className = ownClassName(componentName);
        return className == null ? 0 : activityTypeForClass(className);
    }

    /** The Activity class of a flattened component in this installed package, or null. */
    static String ownClassName(final String componentName) {
        return className(PACKAGE_NAME, componentName);
    }

    /**
     * The Activity class of a flattened component installed by {@code packageName}, or null.
     * Compare the result with {@code Activity.class.getName()}, never with a name built from
     * the package: a side-by-side build installs the same classes under another package.
     */
    static String className(final String packageName, final String componentName) {
        if (componentName == null) {
            return null;
        }
        final int separator = componentName.indexOf('/');
        if (separator <= 0 || separator + 1 >= componentName.length()
                || !packageName.equals(componentName.substring(0, separator))) {
            return null;
        }
        final String activityName = componentName.substring(separator + 1);
        // The short form is relative to the installed package.
        return activityName.startsWith(".") ? packageName + activityName : activityName;
    }

    static int activityTypeForClass(final String className) {
        if (INDEPENDENT_CLASS.equals(className)) {
            return FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD;
        }
        return EXTERNAL_HOME_CLASS.equals(className) || PHONE_HOME_CLASS.equals(className)
                ? FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME : 0;
    }

    static boolean isHostClassName(final String className) {
        return activityTypeForClass(className) != 0;
    }
}
