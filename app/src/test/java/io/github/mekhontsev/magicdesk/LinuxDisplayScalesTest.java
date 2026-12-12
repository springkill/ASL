package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class LinuxDisplayScalesTest {
    @Test public void displaysAreKnownByTheirEdidProduct() {
        assertEquals("edid:DEL:41589:DELL S2725QS", LinuxDisplayScales.key("DEL", "41589", "DELL S2725QS"));
        // A built-in panel often names no product, but its manufacturer and product code still identify it.
        assertEquals("edid:QCM:1:", LinuxDisplayScales.key("QCM", "1", ""));
        assertNotEquals(LinuxDisplayScales.key("DEL", "41589", "DELL S2725QS"),
                LinuxDisplayScales.key("DEL", "41590", "DELL S2725QS"));
    }

    @Test public void displaysWithoutAProductIdentityAreNotKeptAcrossProcesses() {
        assertNull(LinuxDisplayScales.key(null, "1", "Virtual"));
        assertNull(LinuxDisplayScales.key("QCM", " ", ""));
    }

    @Test public void chosenScalesStayBetweenHalfAndFourTimes() {
        assertEquals(LinuxDisplayScales.MIN, LinuxDisplayScales.clamp(1));
        assertEquals(210, LinuxDisplayScales.clamp(210));
        assertEquals(LinuxDisplayScales.MAX, LinuxDisplayScales.clamp(9_999));
    }
}
