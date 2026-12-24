package io.github.mekhontsev.magicdesk;

import org.junit.Test;

import static org.junit.Assert.assertTrue;

public final class SystemBarInsetsTest {
    @Test public void consoleReservesKeyboardSpace() throws Exception {
        assertTrue(RuntimeSourceFixture.methods("ConsoleTerminalWindow", "createContentView")
                .contains("UiToolLayout.page(mActivity, UiColor.BACKGROUND, true, 0, 0)"));
        assertTrue(RuntimeSourceFixture.methods("UiToolLayout", "page").contains("SystemBarInsets.addToPadding(page, ime)"));
    }

    @Test public void keyboardPaddingDoesNotAccumulateOrDoubleCountNavigation() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Insets {
                    final int left, top, right, bottom;
                    Insets(int l,int t,int r,int b) { left=l; top=t; right=r; bottom=b; }
                    static final Insets NONE=new Insets(0,0,0,0);
                    static Insets of(int l,int t,int r,int b) { return new Insets(l,t,r,b); }
                    static Insets max(Insets a,Insets b) {
                        return of(Math.max(a.left,b.left),Math.max(a.top,b.top),Math.max(a.right,b.right),Math.max(a.bottom,b.bottom));
                    }
                    @Override public boolean equals(Object value) {
                        return value instanceof Insets b && left==b.left && top==b.top && right==b.right && bottom==b.bottom;
                    }
                }
                static class Rect {
                    int left,top,right,bottom;
                    Rect(int l,int t,int r,int b) { left=l;top=t;right=r;bottom=b; }
                }
                static class Intent {
                    Rect previous;
                    <T> T getParcelableExtra(String key,Class<T> type) { return type.cast(previous); }
                }
                static class HostedWindowPresentation { interface ContentHost {} int changes; void viewerChanged() { changes++; } }
                static class HostedUiScale {
                    static class Area {}
                    static Area measure(Activity activity) { return new Area(); }
                }
                static class Activity {
                    Intent intent=new Intent(); boolean multi=true, finishing, destroyed;
                    Window w=new Window(); Display display=new Display();
                    DisplayManager manager=new DisplayManager(); InputManager input=new InputManager();
                    Window getWindow() { return w; } Display getDisplay() { return display; }
                    public void onConfigurationChanged(Configuration c) {}
                    protected void onCreate(Bundle state) {}
                    protected void onStart() {} protected void onStop() {}
                    public void onWindowFocusChanged(boolean focused) {}
                    protected void onDestroy() {}
                    Intent getIntent() { return intent; }
                    boolean isInMultiWindowMode() { return multi; }
                    boolean isFinishing() { return finishing; }
                    boolean isDestroyed() { return destroyed; }
                    <T> T getSystemService(Class<T> type) {
                        return type.cast(type == InputManager.class ? (Object) input : manager);
                    }
                }
                static class InputManager {
                    interface InputDeviceListener {
                        void onInputDeviceAdded(int id); void onInputDeviceRemoved(int id); void onInputDeviceChanged(int id);
                    }
                    InputDeviceListener listener;
                    void registerInputDeviceListener(InputDeviceListener l, Handler h) { listener=l; }
                    void unregisterInputDeviceListener(InputDeviceListener l) { if (listener==l) listener=null; }
                }
                static class PhysicalKeyboardSoftInput {
                    static boolean keyboard;
                    static boolean connected() { return keyboard; }
                    static int softInputMode(int current, boolean keyboard) { return (current & ~0x0f) | (keyboard ? 3 : 0); }
                }
                static class WindowManager { static class LayoutParams { int softInputMode = 0x10; } }
                static class DesktopRuntimeBridge {
                    static final java.util.Set<Integer> workspaces=new java.util.HashSet<>();
                    static boolean hasWorkspace(int displayId) { return workspaces.contains(displayId); }
                }
                static class Bundle {}
                static class Looper { static Looper getMainLooper() { return new Looper(); } }
                static class Handler { Handler(Looper looper) {} }
                static class DisplayManager {
                    interface DisplayListener {
                        void onDisplayAdded(int id); void onDisplayChanged(int id); void onDisplayRemoved(int id);
                    }
                    DisplayListener listener; java.util.Set<Integer> live=new java.util.HashSet<>(List.of(0, 1, 2));
                    void registerDisplayListener(DisplayListener l, Handler h) { listener=l; }
                    void unregisterDisplayListener(DisplayListener l) { if (listener==l) listener=null; }
                    Display getDisplay(int id) { return live.contains(id) ? new Display() : null; }
                    void remove(int id) { live.remove(id); }
                }
                static class WindowInsets {
                    static class Type {
                        static int systemBars() { return 1; }
                        static int displayCutout() { return 2; }
                        static int ime() { return 4; }
                        static int captionBar() { return 8; }
                        static int statusBars() { return 16; }
                        static int navigationBars() { return 32; }
                    }
                    int visible;
                    boolean isVisible(int type) { return (visible & type) == type; }
                    int keyboard, requested, caption;
                    Insets getInsets(int mask) {
                        if(mask==8) return Insets.of(0,caption,0,0);
                        requested=mask;
                        return new Insets((mask&2)!=0?30:0, (mask&1)!=0?24:0, 0,
                                Math.max((mask&1)!=0?20:0, (mask&4)!=0?keyboard:0));
                    }
                }
                static class View {
                    interface Listener { WindowInsets apply(View view,WindowInsets insets); }
                    int left=8,top=6,right=8,bottom=6; Listener listener;
                    WindowInsets published;
                    WindowInsets getRootWindowInsets() { return published; }
                    void requestApplyInsets() {}
                    int getPaddingLeft() { return left; } int getPaddingTop() { return top; }
                    int getPaddingRight() { return right; } int getPaddingBottom() { return bottom; }
                    void setPadding(int l,int t,int r,int b) { left=l;top=t;right=r;bottom=b; }
                    void setOnApplyWindowInsetsListener(Listener value) { listener=value; }
                }
                static class Configuration {}
                static class Display {
                    static final int DEFAULT_DISPLAY=0, INVALID_DISPLAY=-1; int id; int getDisplayId() {return id;}
                }
                static class WindowInsetsController {
                    static final int BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE=2;
                    int hides, shown, behavior=5;
                    int getSystemBarsBehavior(){return behavior;} void setSystemBarsBehavior(int b){behavior=b;}
                    void hide(int mask){hides++;} void show(int mask){shown=mask;}
                }
                static class Window {
                    View decor=new View(); WindowInsetsController controller=new WindowInsetsController();
                    boolean fits=true; void setDecorFitsSystemWindows(boolean value){fits=value;}
                    WindowManager.LayoutParams attributes=new WindowManager.LayoutParams();
                    WindowManager.LayoutParams getAttributes(){return attributes;}
                    void setSoftInputMode(int mode){attributes.softInputMode=mode;}
                    View getDecorView(){return decor;} WindowInsetsController getInsetsController(){return controller;}
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("HostedViewerActivity", "HostedViewerActivity")
                        + "static " + RuntimeSourceFixture.nestedClass("CaptionInsetsHandoff", "CaptionInsetsHandoff") + """
                static class Viewer extends HostedViewerActivity {
                    final HostedWindowPresentation presentation = new HostedWindowPresentation();
                    protected HostedWindowPresentation viewerPresentation() { return presentation; }
                    boolean desktop=true, follows; int detached; public boolean wholeDesktopViewer(){return desktop;}
                    protected boolean followsToDefaultDisplay(int removed) { return follows; }
                    public void detachHostedWindow() { detached++; finishing=true; }
                }
                static class SystemBarInsets {
                    static final String CAPTION_HANDOFF="caption";
                """ + RuntimeSourceFixture.methods("SystemBarInsets", "addToPadding").replace("Predicate<","java.util.function.Predicate<") + """
                }
                public static void verify() {
                    View view=new View(); WindowInsets insets=new WindowInsets();
                    SystemBarInsets.addToPadding(view,true);
                    check(view.listener.apply(view,insets)==insets, "insets consumed for child views");
                    check(insets.requested==7 && view.bottom==26, "missing inset types or base padding");
                    check(view.left==38 && view.top==30 && view.right==8, "bars or cutout not reserved");
                    insets.keyboard=300; view.listener.apply(view,insets);
                    check(view.bottom==306, "keyboard missing or navigation double counted");
                    view.listener.apply(view,insets);
                    check(view.bottom==306 && view.top==30, "padding accumulated");
                    insets.keyboard=0; view.listener.apply(view,insets);
                    check(view.bottom==26, "hidden keyboard left padding behind");
                    View other=new View(); SystemBarInsets.addToPadding(other);
                    insets.keyboard=300; other.listener.apply(other,insets);
                    check(insets.requested==3 && other.bottom==26, "changed non-IME consumers");
                    Activity host=new Activity(); host.intent.previous=new Rect(0,40,0,0);
                    View restored=new View(); SystemBarInsets.addToPadding(restored,true,host);
                    restored.published=new WindowInsets();
                    restored.listener.apply(restored,insets);
                    check(restored.top==46 && restored.bottom==306, "first layout lost the known caption or IME");
                    restored.listener.apply(restored,insets);
                    check(restored.top==46, "caption padding accumulated");
                    restored.published.caption=32; restored.listener.apply(restored,insets);
                    check(restored.top==30, "caption consumed by DecorView was counted twice");
                    restored.published.caption=0; restored.listener.apply(restored,insets);
                    check(restored.top==30, "hidden caption restored stale handoff");
                    View fullscreen=new View(); SystemBarInsets.addToPadding(fullscreen,true,host);
                    host.multi=false; fullscreen.listener.apply(fullscreen,insets);
                    check(fullscreen.top==30, "fullscreen retained caption handoff");
                    host.multi=true; fullscreen.listener.apply(fullscreen,insets);
                    check(fullscreen.top==30, "old caption returned on later multiwindow entry");
                    Viewer viewer=new Viewer(); View root=new View(); viewer.installViewerInsets(root);
                    var area=Viewer.displayArea(viewer);
                    check(area==Viewer.displayArea(viewer), "queried display again without configuration change");
                    viewer.onConfigurationChanged(new Configuration());
                    check(area!=Viewer.displayArea(viewer), "retained obsolete display metrics");
                    var bars=viewer.w.controller; viewer.w.decor.published=insets;
                    insets.visible=32; insets.keyboard=0; root.listener.apply(root,insets);
                    check(bars.hides==0 && bars.shown==0, "windowed host took the system bars");
                    viewer.multi=false; viewer.display.id=1; DesktopRuntimeBridge.workspaces.add(1);
                    root.listener.apply(root,insets);
                    check(bars.hides==0, "a whole desktop took the bars of a display that hosts a Desktop");
                    Viewer monitor=new Viewer(); View monitorRoot=new View(); monitor.installViewerInsets(monitorRoot);
                    monitor.multi=false; monitor.display.id=3; monitor.w.decor.published=insets;
                    monitorRoot.listener.apply(monitorRoot,insets);
                    check(!monitor.w.fits && monitor.w.controller.hides==1,
                            "an extended desktop's monitor kept the external display's bars");
                    viewer.display.id=0; viewer.desktop=false; root.listener.apply(root,insets);
                    check(bars.hides==0, "individual client acquired desktop immersion");
                    viewer.desktop=true; root.listener.apply(root,insets);
                    check(!viewer.w.fits && bars.hides==1 && root.left==8 && root.top==6, "phone desktop retained a band");
                    root.listener.apply(root,insets);
                    check(bars.hides==1, "transient swipe was hidden");
                    insets.keyboard=300; insets.visible=36; root.listener.apply(root,insets);
                    check(root.bottom==306 && bars.hides==1, "keyboard overlap");
                    insets.keyboard=0; insets.visible=32; root.listener.apply(root,insets);
                    check(root.bottom==6 && bars.hides==2, "IME left navigation visible");
                    viewer.clientFullscreen(true); viewer.multi=true; root.listener.apply(root,insets);
                    check(viewer.w.fits && bars.shown==0, "viewer exit revoked independent client request");
                    viewer.clientFullscreen(false);
                    check(bars.shown==32 && bars.behavior==5, "previously hidden status bar or behavior not preserved");

                    Viewer external=new Viewer(); external.display.id=2; external.onCreate(null);
                    var removal=external.manager.listener;
                    removal.onDisplayRemoved(1);
                    check(external.detached==0, "another display's removal detached the viewer");
                    // Android evacuates the removed output's task before the app hears of the removal.
                    external.manager.remove(2); external.display.id=0; external.onConfigurationChanged(new Configuration());
                    removal.onDisplayRemoved(2);
                    check(external.detached==1, "an evacuated whole desktop stayed on the phone");
                    removal.onDisplayRemoved(2);
                    check(external.detached==1, "a removal detached twice");
                    Viewer lone=new Viewer(); lone.follows=true; lone.display.id=4; lone.onCreate(null);
                    lone.manager.remove(4); lone.display.id=0; lone.onConfigurationChanged(new Configuration());
                    lone.manager.listener.onDisplayRemoved(4);
                    check(lone.detached==0, "a desktop shown nowhere else did not return to the built-in display");
                    lone.manager.listener.onDisplayRemoved(4);
                    lone.manager.listener.onDisplayRemoved(0);
                    check(lone.detached==0, "a desktop that returned to the built-in display detached later");
                    lone.onDestroy();
                    check(external.w.attributes.softInputMode==0x10, "a touch-only viewer hid the IME on focus");
                    PhysicalKeyboardSoftInput.keyboard=true;
                    external.input.listener.onInputDeviceAdded(7);
                    check(external.w.attributes.softInputMode==0x13,
                            "a connected Bluetooth keyboard still let focus show the IME");
                    PhysicalKeyboardSoftInput.keyboard=false;
                    external.input.listener.onInputDeviceRemoved(7);
                    check(external.w.attributes.softInputMode==0x10, "removing the keyboard kept the IME hidden");
                    external.onDestroy();
                    check(external.manager.listener==null, "display listener leaked");
                    check(external.input.listener==null, "keyboard listener leaked");

                    Viewer moved=new Viewer(); moved.display.id=2; moved.onCreate(null);
                    moved.display.id=1; moved.onConfigurationChanged(new Configuration());
                    moved.manager.remove(2); moved.manager.listener.onDisplayRemoved(2);
                    check(moved.detached==0, "a viewer the user moved followed its old display");
                    moved.manager.listener.onDisplayRemoved(1);
                    check(moved.detached==1, "a moved viewer ignored its new display's removal");

                    Viewer client=new Viewer(); client.desktop=false; client.display.id=2; client.onCreate(null);
                    client.manager.remove(2); client.manager.listener.onDisplayRemoved(2);
                    check(client.detached==0, "an individual client lost its window with the display");
                }
                """);
    }
}
