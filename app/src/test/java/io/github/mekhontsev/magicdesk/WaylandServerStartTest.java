package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class WaylandServerStartTest {
    @Test public void initialMonitorUsesTheSameLimitedAndAdjustedScaleAsViewers() throws Exception {
        RuntimeSourceFixture.verify("""
                static class AppPresentationProfile { static boolean isValidScale(int percent) { return true; } }
                static class CommandExecution {
                    interface Completion { }
                    final int uid=10123; final Object termux=new Object(); final String home="/data/termux/home";
                    String command;
                    Closeable start(String command,String directory,String id,Object input,Completion done) {
                        this.command=command; return () -> { };
                    }
                }
                static class ApplicationInfo { String sourceDir="/app.apk", nativeLibraryDir="/lib"; }
                static class Context {
                    ApplicationInfo getApplicationInfo() { return new ApplicationInfo(); }
                    String getPackageName() { return "magicdesk"; }
                }
                static class Renderer { String id="software"; }
                static class Configured { void configure(Map<String,String> environment) { } }
                static class LinuxAppearanceLaunch { static void useExecutorAdmission(Map<String,String> environment) { } }
                static class HostedKeyboardData {
                    static String prepare(Context context,CommandExecution commands,String keyboard) { return keyboard; }
                }
                static class HostedServerProcess {
                    interface Prepare { void run() throws Exception; }
                    static Closeable start(List<String> command,Map<String,String> environment,Path path,String id,
                            Prepare prepare,CommandExecution.Completion done) { throw new AssertionError("wrong executor"); }
                }
                static class WaylandServer { }
                static class Os { static void chmod(String path,int mode) { } }
                static String q(String value) { return value; }
                boolean needsBroker() { return false; }
                final Context context=new Context(); final Renderer renderer=new Renderer();
                final CommandExecution commands=new CommandExecution();
                final Configured guestFiles=new Configured(), appearance=new Configured();
                final String id="session", token="token", executorPackage="termux", directory="/run/session",
                        fileEnvironment="", keyboard="";
                Area initialArea;
                public static void verify() throws Exception {
                    var execution=new Fixture();
                    execution.initialArea=new Area(1216,2498,resolve(520,1216,2498));
                    for (int percent : new int[]{100,150}) {
                        execution.startServerProcess(percent,null);
                        String started=execution.commands.command;
                        double scale=execution.initialArea.adjusted(percent);
                        check(Math.abs(scale-1216/600.0*percent/100)<.001,"size limit ignored: "+scale);
                        check(started.contains("MAGICDESK_WAYLAND_SCALE="+scale+" ")
                                && started.contains("MAGICDESK_WAYLAND_WIDTH=1216 MAGICDESK_WAYLAND_HEIGHT=2498 "),
                                "server starts at another scale: "+started);
                    }
                }
                """ + RuntimeSourceFixture.nestedClass("HostedUiScale", "Area").replace("record Area", "static record Area")
                + RuntimeSourceFixture.methods("HostedUiScale", "adjust", "resolve")
                + RuntimeSourceFixture.methods("WaylandExecution", "startServerProcess")
                        .replace("io.github.mekhontsev.magicdesk.hosted.HostedRenderer.ENVIRONMENT", "\"RENDERER\"")
                        .replace("android.system.Os", "Os"));
    }
}
