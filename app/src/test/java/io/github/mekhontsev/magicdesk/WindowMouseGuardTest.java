package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import org.junit.Test;

public final class WindowMouseGuardTest {
    /** Firmware that moves an unassociated mouse to the newest display and leaves it there. */
    private static final class Firmware implements WindowMouseGuard.Host, InputRoutingLease.Storage {
        final Map<Integer, String> displays = new LinkedHashMap<>(Map.of(0, "phone"));
        final Map<String, String> associations = new LinkedHashMap<>();
        final Map<String, InputRoutingLease.Entry> journal = new LinkedHashMap<>();
        final List<String> mice = new ArrayList<>(List.of("usb"));
        final List<IOException> failures = new ArrayList<>();
        String defaultMouse = "phone";
        boolean observed, denied;

        void add(int id, String uniqueId) { displays.put(id, uniqueId); defaultMouse = uniqueId; }
        String mouse(String port) { return associations.getOrDefault(port, defaultMouse); }
        @Override public String displayUniqueId(int id) throws IOException {
            if (!displays.containsKey(id) || displays.get(id).startsWith("private")) throw new IOException("no display " + id);
            return displays.get(id);
        }
        @Override public boolean present(String uniqueId) { return displays.containsValue(uniqueId); }
        @Override public String inventory() {
            var text = new StringBuilder("Input Manager State:\n  Unique Id Associations:\n");
            associations.forEach((port, id) -> text.append("    port: ").append(port).append("  uniqueId: ").append(id).append('\n'));
            text.append("Event Hub State:\n  Devices:\n");
            for (int i = 0; i < mice.size(); i++) text.append("    ").append(i + 1).append(": Mouse\n      Classes: CURSOR | EXTERNAL\n")
                    .append("      Path: /dev/input/event").append(i).append("\n      Location: ").append(mice.get(i))
                    .append("\n      Identifier: vendor=0x1234, product=0x0001\n");
            text.append("Input Reader State (Nums of device: 1):\n");
            for (var display : displays.entrySet()) if (!mice.isEmpty() && display.getValue().equals(mouse(mice.get(0))))
                text.append("  PointerController:\n    Pointer Display ID: ").append(display.getKey()).append('\n');
            return text.append("Input Dispatcher State:\n").toString();
        }
        @Override public FrameworkInputRoutingSnapshot snapshot() throws IOException {
            return FrameworkInputRoutingSnapshot.parse(inventory());
        }
        @Override public void setUniqueId(String port, String id) throws IOException {
            if (denied) throw new IOException("denied");
            if (id == null) associations.remove(port); else associations.put(port, id);
        }
        @Override public void setDisplayPort(String port, Integer display) { throw new AssertionError(); }
        @Override public Map<String, InputRoutingLease.Entry> read() { return new LinkedHashMap<>(journal); }
        @Override public void write(Map<String, InputRoutingLease.Entry> entries) { journal.clear(); journal.putAll(entries); }
        @Override public void observe(boolean enabled) { assertNotEquals(observed, enabled); observed = enabled; }
        @Override public void failed(IOException error) { failures.add(error); }
    }

    @Test public void windowDisplaysNeitherCaptureNorStrandTheMouse() {
        var firmware = new Firmware();
        var guard = new WindowMouseGuard(firmware, firmware);
        guard.prepare(0);
        firmware.add(30, "private:30");
        assertEquals("phone", firmware.mouse("usb"));
        firmware.mice.add("bluetooth");
        guard.mouseAdded();
        assertEquals("phone", firmware.mouse("bluetooth"));
        firmware.displays.remove(30);
        guard.displayRemoved();
        assertEquals("a dead default display is still selected", "private:30", firmware.defaultMouse);
        assertEquals("phone", firmware.mouse("usb"));
        // A monitor connected later behaves as it does without this guard.
        firmware.add(2, "monitor");
        guard.ordinaryDisplayAdded();
        assertEquals("monitor", firmware.mouse("usb"));
        assertTrue(firmware.associations.isEmpty() && firmware.journal.isEmpty() && !firmware.observed);
        assertTrue(firmware.failures.isEmpty());
    }

    @Test public void theMouseFollowsTheLinuxDesktopAndLeavesRemovedDisplays() {
        var firmware = new Firmware();
        firmware.add(2, "monitor");
        var guard = new WindowMouseGuard(firmware, firmware);
        guard.prepare(0);
        assertEquals("the mouse stays where the user has it", "monitor", firmware.mouse("usb"));
        firmware.add(30, "private:30");
        guard.follow(0);
        assertEquals("monitor", firmware.mouse("usb"));
        guard.follow(2);
        assertEquals("monitor", firmware.mouse("usb"));
        guard.follow(0);
        assertEquals("phone", firmware.mouse("usb"));
        guard.follow(2);
        firmware.displays.remove(2);
        guard.displayRemoved();
        assertEquals("phone", firmware.mouse("usb"));
    }

    @Test public void aUserAssociationIsNeverChanged() {
        var firmware = new Firmware();
        firmware.associations.put("usb", "monitor");
        var guard = new WindowMouseGuard(firmware, firmware);
        guard.prepare(0);
        guard.follow(0);
        guard.ordinaryDisplayAdded();
        assertEquals(Map.of("usb", "monitor"), firmware.associations);
    }

    @Test public void inputControlOwnsAssociationsAlone() {
        var firmware = new Firmware();
        var guard = new WindowMouseGuard(firmware, firmware);
        guard.prepare(0);
        firmware.add(30, "private:30");
        guard.suspend();
        assertTrue(firmware.associations.isEmpty());
        guard.mouseAdded();
        guard.prepare(0);
        assertTrue("associated during Desktop input", firmware.associations.isEmpty());
        firmware.displays.put(2, "monitor");
        guard.resume(2);
        assertEquals("monitor", firmware.mouse("usb"));
        guard.suspend();
        firmware.displays.remove(2);
        guard.resume(2);
        assertEquals("phone", firmware.mouse("usb"));
    }

    @Test public void inputControlWithoutWindowsIsUntouched() {
        var firmware = new Firmware();
        var guard = new WindowMouseGuard(firmware, firmware);
        guard.suspend();
        guard.resume(0);
        assertTrue(firmware.associations.isEmpty() && !firmware.observed);
    }

    @Test public void aReplacementServiceKeepsTheMouseReachable() {
        var firmware = new Firmware();
        new WindowMouseGuard(firmware, firmware).prepare(0);
        firmware.add(30, "private:30");
        firmware.displays.remove(30);
        firmware.observed = false;
        var next = new WindowMouseGuard(firmware, firmware);
        next.adopt();
        assertEquals("phone", firmware.mouse("usb"));
        firmware.add(2, "monitor");
        next.ordinaryDisplayAdded();
        assertTrue(firmware.associations.isEmpty());
    }

    @Test public void aRefusedAssociationDoesNotPreventTheWindow() {
        var firmware = new Firmware();
        firmware.denied = true;
        new WindowMouseGuard(firmware, firmware).prepare(0);
        assertEquals(1, firmware.failures.size());
    }
}
