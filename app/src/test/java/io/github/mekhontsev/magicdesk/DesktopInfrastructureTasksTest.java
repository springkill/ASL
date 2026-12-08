package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class DesktopInfrastructureTasksTest {
    @Test
    public void classifiesDesktopChromeAndBackstop() {
        assertTrue(DesktopInfrastructureTasks.isComponentName(
                componentName("DesktopChromeActivity")));
        assertTrue(DesktopInfrastructureTasks.isComponentName(
                componentName("TaskAreaBackstopActivity")));
        // The hidden chrome-area HOME root is never an application boundary.
        assertTrue(DesktopInfrastructureTasks.isComponentName(
                componentName("PhoneHomePlaceholderActivity")));
        assertFalse(DesktopInfrastructureTasks.isUiComponentName(
                componentName("PhoneHomePlaceholderActivity")));
    }

    @Test
    public void doesNotClassifyDesktopHostOrApplication() {
        assertFalse(DesktopInfrastructureTasks.isComponentName(
                componentName("DiagnosticsActivity")));
        assertFalse(DesktopInfrastructureTasks.isComponentName(
                componentName("DesktopActivity")));
        assertFalse(DesktopInfrastructureTasks.isComponentName(
                "org.example/org.example.MainActivity"));
        assertFalse(DesktopInfrastructureTasks.isComponentName(null));
    }

    @Test
    public void identifiesItsClassesWhateverPackageInstallsThem() {
        // Android reports the full class name when the installed package is
        // not the Java namespace, as in a side-by-side build.
        final String sideBySide = "io.github.mekhontsev.magicdesk.adbtest";
        final String chrome = DesktopChromeActivity.class.getName();
        assertEquals(chrome, DesktopHostComponents.className(sideBySide, sideBySide + "/" + chrome));
        assertEquals(sideBySide + ".Local",
                DesktopHostComponents.className(sideBySide, sideBySide + "/.Local"));
        assertNull(DesktopHostComponents.className(sideBySide,
                "io.github.mekhontsev.magicdesk/" + chrome));
        assertNull(DesktopHostComponents.className(sideBySide, sideBySide + "/"));
        assertNull(DesktopHostComponents.className(sideBySide, null));
        for (final Class<?> type : new Class<?>[]{DesktopChromeActivity.class,
                TaskAreaBackstopActivity.class, PhoneHomePlaceholderActivity.class}) {
            assertTrue(type.getName(), DesktopInfrastructureTasks.isComponentName(
                    BuildConfig.APPLICATION_ID + "/" + type.getName()));
        }
        assertTrue(DesktopInfrastructureTasks.isUiComponentName(
                BuildConfig.APPLICATION_ID + "/" + chrome));
        assertTrue(DesktopInfrastructureTasks.isRegularLauncher(
                BuildConfig.APPLICATION_ID + "/" + LauncherSecondaryHomeActivity.class.getName()));
        assertTrue(DesktopHostComponents.isHostComponentName(
                BuildConfig.APPLICATION_ID + "/" + DesktopActivity.class.getName()));
    }

    private static String componentName(final String simpleName) {
        // Flattened as Android reports it: the short form only applies to a
        // class inside the installed package, which a side-by-side build is not.
        final String packageName = BuildConfig.APPLICATION_ID;
        final String className = DesktopInfrastructureTasksTest.class.getPackageName()
                + "." + simpleName;
        return className.startsWith(packageName + ".")
                ? packageName + "/" + className.substring(packageName.length())
                : packageName + "/" + className;
    }

    @Test
    public void onlyHomeInAnAuxiliaryAreaIsInfrastructure() {
        for (String name : new String[]{"LauncherHomeActivity", "LauncherSecondaryHomeActivity"}) {
            String launcher = componentName(name);
            assertTrue(DesktopInfrastructureTasks.isAuxiliaryHome(true, 20001, launcher, launcher));
            assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(true, 1, launcher, launcher));
            assertFalse(DesktopHostComponents.isHostComponentName(launcher));
        }
        final String home = componentName("PhoneHomeActivity");
        assertTrue(DesktopInfrastructureTasks.isAuxiliaryHome(true, 20001, home, home));
        assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(true, 1, home, home));
        assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(true, -1, home, home));
        assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(false, 20001, home, home));
        assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(true, 20001,
                "example/.Home", "example/.Home"));
        assertFalse(DesktopInfrastructureTasks.isAuxiliaryHome(false, 20001,
                componentName("FileManagerActivity"), componentName("FileManagerActivity")));
    }
}
