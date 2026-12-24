package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class WaylandHostDensityTest {
    @Test public void monitorMovePublishesOneConsistentSizeAndScaleInEitherCallbackOrder() throws Exception {
        RuntimeSourceFixture.verify("""
                final Activity activity = new Activity();
                final Output output = new Output();
                int refresh = -1, surfaceWidth, surfaceHeight;
                float scale = 1, appliedScale;
                record Display(float rate) { float getRefreshRate() { return rate; } }
                static class HostedFrameRate { static int milliHz(float rate) { return Math.round(rate * 1000); } }
                static class Activity {
                    Display display = new Display(120);
                    Display getDisplay() { return display; }
                }
                static class Surface { }
                static class Output {
                    List<Integer> rates = new ArrayList<>();
                    List<Double> scales = new ArrayList<>();
                    List<String> logical = new ArrayList<>();
                    void refresh(int rate) { rates.add(rate); }
                    void scale(double value) { scales.add(value); }
                    void setSurface(Surface surface, int width, int height, double scale) {
                        if (surface != null) logical.add(Math.round(width / scale) + "x" + Math.round(height / scale));
                    }
                }
                public static void verify() {
                    for (boolean layoutFirst : new boolean[]{true, false}) {
                        var host = new Fixture();
                        var surface = new Surface();
                        host.scale = 2;
                        host.setSurface(surface, 2560, 1440);
                        host.laidOut(2560, 1440);
                        host.activity.display = new Display(60);
                        host.updateRefresh();
                        host.updateRefresh();
                        host.scale = 1.25f;
                        if (layoutFirst) host.laidOut(1920, 1080);
                        host.setSurface(surface, 1920, 1080);
                        host.laidOut(1920, 1080);
                        host.setSurface(surface, 1000, 600);
                        check(host.output.scales.isEmpty(), "new scale sent against old pixel size");
                        check(host.output.logical.equals(List.of("1280x720","1536x864","800x480")),
                                "unexpected client geometry: " + host.output.logical);
                        host.activity.display = new Display(75);
                        host.updateRefresh();
                        host.laidOut(1000, 600);
                        check(host.output.scales.isEmpty(), "equal-density display republished scale");
                        host.activity.display = new Display(120);
                        host.updateRefresh();
                        check(host.output.rates.equals(List.of(60000, 75000, 120000)), "output lost its display's refresh rate");
                        host.scale = 1.95f;
                        host.laidOut(1000, 600);
                        host.laidOut(1000, 600);
                        host.scale = 2.925f;
                        host.laidOut(1000, 600);
                        host.setSurface(null, 0, 0);
                        host.scale = 1;
                        host.laidOut(1000, 600);
                        host.setSurface(surface, 1000, 600);
                        check(host.output.scales.equals(List.of((double)1.95f, (double)2.925f)),
                                "scale-only updates lost or duplicated: " + host.output.scales);
                        check(host.output.logical.get(3).equals("1000x600"), "reattach lost 1x scale");
                    }
                }
                """ + RuntimeSourceFixture.methods("WaylandHostBinding", "updateRefresh")
                + RuntimeSourceFixture.methods("WaylandSurfaceOutput", "setSurface", "laidOut").replace("@Override", ""));
    }

    @Test public void constraintsPlacementAndOutputUseTheSameSessionScale() throws Exception {
        RuntimeSourceFixture.verify("""
                int scalePercent = 125;
                boolean desktop;
                static class Activity { float temporary; Float chosen; Object getDisplay() { return this; } }
                static class LinuxDisplayScales {
                    static Float load(Activity activity, Object display) { return activity.chosen; }
                }
                static class HostedViewerActivity {
                    record Area(float automatic) {
                        float adjusted(int percent) { return automatic * percent / 100f; }
                    }
                    static Area displayArea(Activity a) { return new Area(1.5f); }
                }
                static class HostedStartupWindow {
                    static float scale(Activity a, float fallback) { return a.temporary == 0 ? fallback : a.temporary; }
                }
                public static void verify() {
                    var session = new Fixture();
                    var activity = new Activity();
                    check(session.unitScale(activity) == 1.875f, "lost user adjustment");
                    activity.chosen = 1.25f;
                    check(session.unitScale(activity) == 1.875f, "application window took a desktop's display scale");
                    session.desktop = true;
                    check(session.unitScale(activity) == 1.25f, "whole desktop lost its user's scale for this display");
                    activity.chosen = null;
                    check(session.unitScale(activity) == 1.875f, "whole desktop without a choice is not automatic");
                    activity.temporary = 2;
                    check(session.unitScale(activity) == 2, "temporary host changed its placement scale");
                }
                """ + RuntimeSourceFixture.methods("WaylandSessions", "unitScale")
                        .replace("android.app.Activity", "Activity").replace("@Override", ""));
    }
}
