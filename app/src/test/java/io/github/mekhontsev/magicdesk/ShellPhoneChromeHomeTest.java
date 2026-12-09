package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ShellPhoneChromeHomeTest {
    private static final String STUBS = """
            static class Display { static final int DEFAULT_DISPLAY=0, INVALID_DISPLAY=-1; }
            static class BuildConfig { static final String APPLICATION_ID="test"; }
            static class TaskDisplayAreaHandle { enum Parent { DEFAULT_TASK_CONTAINER; int featureId(){return 1;} } }
            static class RemoteException extends Exception {}
            static class Log { static void w(String tag,String msg,Exception e){throw new AssertionError(e);} }
            static class FrameworkTaskSnapshot {
                static final int ACTIVITY_TYPE_HOME=2;
                int taskId=31,rootTaskId=31,displayId=0,userId=1,activityType=2,displayAreaFeatureId=42;
                String componentName="vendor/.Home",topActivityName=componentName;
                boolean visible=true;
                Object task=this;
                boolean isHome(){return activityType==2;}
            }
            static class Root { int id=30,type=2,feature=42; int[] children={31}; }
            static class FrameworkTaskSnapshotSource {
                static FrameworkTaskSnapshot live;
                static FrameworkTaskSnapshot findTask(Object s,int d,int t) throws ReflectiveOperationException {
                    return live;
                }
            }
            static class HiddenTaskApi {
                static List<Root> roots=new ArrayList<>();
                static Object findTask(Object s,int d,int t) throws ReflectiveOperationException {
                    return FrameworkTaskSnapshotSource.live;
                }
                static List<?> getRootTaskInfos(Object s,int d){return roots;}
                static int getTaskId(Object r){return ((Root) r).id;}
                static int getTaskActivityType(Object r){return ((Root) r).type;}
                static int getTaskDisplayAreaFeatureId(Object r){return ((Root) r).feature;}
                static int[] getRootTaskChildTaskIds(Object r){return ((Root) r).children;}
            }
            static class Launcher {
                boolean allowed; int presented;
                boolean presentPhoneHomeForLauncher(int u,String c) throws RemoteException {
                    presented++; return allowed;
                }
            }
            Object service=new Object(); Launcher launcher=new Launcher();
            java.util.function.IntSupplier chromeArea=()->42;
            boolean enabled; int contained=-1,containedRoot=-1,lastVisible=-1;
            List<Object> targets=new ArrayList<>();
            List<Boolean> changes=new ArrayList<>();
            void setContained(Object task,boolean value){
                targets.add(task);
                changes.add(value);
            }
            """;

    @Test public void containmentRequiresLiveConsentAndEndsWithItsTask() throws Exception {
        RuntimeSourceFixture.verify(STUBS + """
                public static void verify(){
                    var f=new Fixture(); var t=new FrameworkTaskSnapshot();
                    FrameworkTaskSnapshotSource.live=t;
                    f.configure(true); f.route(42,t);
                    check(f.changes.isEmpty(),"hidden without active lease");
                    f.launcher.allowed=true;
                    var moved=new FrameworkTaskSnapshot(); moved.displayAreaFeatureId=1;
                    FrameworkTaskSnapshotSource.live=moved;
                    f.route(42,t); check(f.changes.isEmpty(),"acted on a stale observation");
                    FrameworkTaskSnapshotSource.live=t;
                    f.observe(List.of(t)); f.route(42,t);
                    check(f.changes.equals(List.of(true)),"repeated window transaction");
                    check(f.targets.get(0)==t,"a root task contains itself");
                    f.configure(false);
                    check(f.changes.equals(List.of(true,false)),"containment outlived lease");
                    f.configure(true); f.route(42,t); f.removed(t.taskId); f.configure(false);
                    check(f.changes.equals(List.of(true,false,true)),"touched a removed task");
                }
                """ + methods());
    }

    @Test public void aNestedLauncherIsContainedThroughItsOwnRootHomeTask() throws Exception {
        RuntimeSourceFixture.verify(STUBS + """
                public static void verify(){
                    var f=new Fixture(); var t=new FrameworkTaskSnapshot(); t.rootTaskId=30;
                    var root=new Root(); HiddenTaskApi.roots.add(root);
                    FrameworkTaskSnapshotSource.live=t;
                    f.launcher.allowed=true; f.configure(true);
                    f.route(42,t);
                    check(f.targets.equals(List.of(root)),"focus stays with the uncontained root");
                    f.configure(false);
                    check(f.targets.equals(List.of(root,root)) && f.changes.equals(List.of(true,false)),
                            "the root was not restored");
                    root.children=new int[]{31,32}; f.targets.clear(); f.changes.clear();
                    f.configure(true); f.route(42,t);
                    check(f.changes.isEmpty(),"contained a root shared with other tasks");
                    root.children=new int[]{31}; root.feature=1;
                    f.route(42,t);
                    check(f.changes.isEmpty(),"contained a root outside the chrome area");
                }
                """ + methods());
    }

    @Test public void onlyTheFirmwareLauncherInThePhoneAreaPresentsTheDesktopAgain() {
        check(ShellPhoneChromeHome.restartsPhoneLauncher(1, 0, 2, 0, "vendor/.Home", "vendor/.Home"),
                "the Home key restarted the phone launcher");
        check(!ShellPhoneChromeHome.restartsPhoneLauncher(42, 0, 2, 0, "vendor/.Home", "vendor/.Home"),
                "a chrome-area task is routed, not presented");
        check(!ShellPhoneChromeHome.restartsPhoneLauncher(1, 2, 2, 0, "vendor/.Home", "vendor/.Home"),
                "another display");
        check(!ShellPhoneChromeHome.restartsPhoneLauncher(1, 0, 1, 0, "vendor/.Home", "vendor/.Home"),
                "a standard task");
        check(!ShellPhoneChromeHome.restartsPhoneLauncher(1, 0, 2, 0, "vendor/.Home", "vendor/.Other"),
                "another activity above the launcher");
        check(!ShellPhoneChromeHome.restartsPhoneLauncher(1, 0, 2, 0,
                        BuildConfig.APPLICATION_ID + "/io.github.mekhontsev.magicdesk.PhoneHomeActivity",
                        BuildConfig.APPLICATION_ID + "/io.github.mekhontsev.magicdesk.PhoneHomeActivity"),
                "this application's own HOME");
    }

    private static String methods() throws Exception {
        return RuntimeSourceFixture.methods("ShellPhoneChromeHome", "matches", "configure",
                "route", "observe", "departed", "removed", "restore", "containerOf", "findRoot");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
