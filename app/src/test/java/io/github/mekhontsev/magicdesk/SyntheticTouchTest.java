package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class SyntheticTouchTest {
    @Test public void automationGestureReachesLinuxAsOneFingerContact() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static final List<String> contacts=new ArrayList<>();
            static int recycled;
            static class UiAutomation { }
            static class SystemClock { static long now=5; static long uptimeMillis() { return now++; } }
            static class KeyCharacterMap { static final int VIRTUAL_KEYBOARD=-1; }
            static class InputDevice { static final int SOURCE_TOUCHSCREEN=0x1002; }
            enum HostedTouchPhase { BEGIN, UPDATE, END }
            static class AutomationInputSequence { interface PointerSink { void pointer(int action,float x,float y); } }
            static class HostedSurfaceOutput {
                boolean supportsTouch() { return true; } boolean supportsTablet() { return true; }
                void touch(int id,HostedTouchPhase phase,float x,float y,float pressure) {
                    contacts.add(phase+":"+x+","+y+","+pressure);
                }
                void touchFrame() { } void cancelContacts() { contacts.add("CANCEL"); }
                void tablet(boolean eraser,boolean near,float x,float y,float p,float tx,float ty,int buttons) { }
            }
            static class HostedViewport { float contentX(float x) { return x; } float contentY(float y) { return y; } }
            static class MotionEvent {
                static final int ACTION_DOWN=0,ACTION_UP=1,ACTION_MOVE=2,ACTION_CANCEL=3,ACTION_POINTER_DOWN=5,
                    ACTION_POINTER_UP=6,ACTION_HOVER_ENTER=9,ACTION_HOVER_EXIT=10;
                static final int TOOL_TYPE_FINGER=1,TOOL_TYPE_STYLUS=2,TOOL_TYPE_ERASER=4;
                static final int AXIS_TILT=25,AXIS_ORIENTATION=8,BUTTON_STYLUS_PRIMARY=32,BUTTON_STYLUS_SECONDARY=64;
                static class PointerProperties { int id=-1,toolType; }
                static class PointerCoords { float x,y,pressure,size; }
                long down; int action,source,tool,device; float x,y,pressure;
                static MotionEvent obtain(long down,long time,int action,float x,float y,float pressure,float size,int meta,
                        float xp,float yp,int device,int edge) {
                    var e=new MotionEvent(); e.down=down; e.action=action; e.x=x; e.y=y; e.pressure=pressure; e.device=device;
                    return e; // Android leaves the tool type unknown here.
                }
                static MotionEvent obtain(long down,long time,int action,int count,PointerProperties[] props,PointerCoords[] at,
                        int meta,int buttons,float xp,float yp,int device,int edge,int source,int flags) {
                    var e=obtain(down,time,action,at[0].x,at[0].y,at[0].pressure,at[0].size,meta,xp,yp,device,edge);
                    check(count==1 && props[0].id==0 && buttons==0,"not one unpressed contact");
                    e.tool=props[0].toolType; e.source=source; return e;
                }
                void setSource(int value) { source=value; }
                boolean isFromSource(int mask) { return (source & mask)==mask; }
                int getToolType(int i) { return tool; } int getActionMasked() { return action; }
                int getDeviceId() { return device; } int getActionIndex() { return 0; }
                int getPointerId(int i) { return 0; } int getPointerCount() { return 1; }
                int getHistorySize() { return 0; } int getButtonState() { return 0; }
                float getX() { return x; } float getY() { return y; } float getPressure() { return pressure; }
                float getX(int i) { return x; } float getY(int i) { return y; } float getPressure(int i) { return pressure; }
                float getHistoricalX(int i,int h) { return x; } float getHistoricalY(int i,int h) { return y; }
                float getHistoricalPressure(int i,int h) { return pressure; }
                float getAxisValue(int axis) { return 0; } float getHistoricalAxisValue(int axis,int h) { return 0; }
                void recycle() { recycled++; }
            }
            static class FrameworkUiAutomationApi {
                static final HostedDirectInput input=new HostedDirectInput();
                static final HostedSurfaceOutput output=new HostedSurfaceOutput();
                static void inject(UiAutomation automation,MotionEvent event,int display) {
                    check(display==7 && event.device==-1 && event.down==5,"lost display, device or gesture identity");
                    check(input.event(event,output,new HostedViewport()),"touch fell back to mouse emulation: "+event.action);
                }
            }
            public static void verify() {
                var sink=sink(new UiAutomation(),7);
                sink.pointer(MotionEvent.ACTION_DOWN,20,30);
                sink.pointer(MotionEvent.ACTION_MOVE,40,30);
                sink.pointer(MotionEvent.ACTION_UP,40,30);
                check(contacts.subList(0,3).equals(List.of("BEGIN:20.0,30.0,1.0","UPDATE:40.0,30.0,1.0","END:40.0,30.0,0.0"))
                        && recycled==3,"wrong contact stream: "+contacts);
            }
            """ + "static " + RuntimeSourceFixture.nestedClass("SyntheticTouch", "SyntheticTouch")
                + "static " + RuntimeSourceFixture.nestedClass("HostedDirectInput", "HostedDirectInput")
                + RuntimeSourceFixture.methods("AndroidAutomationInput", "sink"));
    }
}
