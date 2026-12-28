package org.reldb.datasheet;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThirdPartyNoticesTest {

    @Test
    void bundledThirdPartyNoticesAndWeakCopyleftLicenseTextsArePresent() throws IOException {
        String notices = readClasspathResource("/META-INF/THIRD-PARTY-NOTICES.txt");
        assertFalse(notices.isBlank());
        assertTrue(notices.contains("OpenHTMLtoPDF"));
        assertTrue(notices.contains("JFreeChart"));
        assertTrue(notices.contains("Logback"));
        assertTrue(notices.contains("H2 Database Engine"));
        assertTrue(notices.contains("JAXB API"));
        assertTrue(notices.contains("CodeMirror"));
        assertTrue(notices.contains("Plotly.js"));

        String epl = readClasspathResource("/META-INF/LICENSE-EPL-2.0.txt");
        assertFalse(epl.isBlank());
        assertTrue(epl.contains("Eclipse Public License - v 2.0"));

        String mpl = readClasspathResource("/META-INF/LICENSE-MPL-2.0.txt");
        assertFalse(mpl.isBlank());
        assertTrue(mpl.contains("Mozilla Public License Version 2.0"));
    }

    private static String readClasspathResource(String path) throws IOException {
        try (InputStream in = ThirdPartyNoticesTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "Missing classpath resource: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
