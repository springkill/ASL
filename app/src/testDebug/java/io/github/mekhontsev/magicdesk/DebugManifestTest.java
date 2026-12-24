package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertTrue;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Element;

public final class DebugManifestTest {
    /** The merger does not expand these names: a leading dot would mean the application ID, not the code package. */
    @Test public void instrumentationNamesAreLoadableClasses() throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        var found = factory.newDocumentBuilder().parse(Path.of("src/debug/AndroidManifest.xml").toFile())
                .getElementsByTagName("instrumentation");
        assertTrue(found.getLength() > 0);
        for (int i = 0; i < found.getLength(); i++) {
            String name = TestManifest.attribute((Element) found.item(i), "name");
            var type = Class.forName(name, false, getClass().getClassLoader());
            assertTrue(name, android.app.Instrumentation.class.isAssignableFrom(type));
        }
    }
}
