package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SemanticVersionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void parsesValidSemVerAndRejectsInvalidFormats() {
        SemanticVersion core = SemanticVersion.parse("1.2.3");
        assertEquals(1, core.major());
        assertEquals(2, core.minor());
        assertEquals(3, core.patch());
        assertNull(core.preRelease());
        assertNull(core.buildMetadata());
        assertFalse(core.isPreRelease());
        assertEquals("1.2.3", core.toCoreString());
        assertEquals("v1.2.3", core.toDisplayString());

        SemanticVersion full = SemanticVersion.parse("0.10.2-alpha.1+build.007");
        assertEquals(0, full.major());
        assertEquals(10, full.minor());
        assertEquals(2, full.patch());
        assertEquals("alpha.1", full.preRelease());
        assertEquals("build.007", full.buildMetadata());
        assertTrue(full.isPreRelease());
        assertEquals("0.10.2-alpha.1", full.withoutBuildMetadata().toString());

        SemanticVersion lenient = SemanticVersion.parseLenient("v2.4.0-rc.1");
        assertEquals(SemanticVersion.of(2, 4, 0, "rc.1", null), lenient);
        assertTrue(SemanticVersion.tryParse("V1.0.0").isPresent());
        assertTrue(SemanticVersion.tryParse("not-a-version").isEmpty());

        assertThrows(IllegalArgumentException.class, () -> SemanticVersion.parse(null));
        assertThrows(IllegalArgumentException.class, () -> SemanticVersion.parse(""));
        assertThrows(IllegalArgumentException.class, () -> SemanticVersion.parse("v1.0.0"));
        assertThrows(IllegalArgumentException.class, () -> SemanticVersion.parse("1.0"));
        assertThrows(IllegalArgumentException.class, () -> SemanticVersion.parse("01.0.0"));
        assertThrows(IllegalArgumentException.class, () -> SemanticVersion.parse("1.0.0-01"));
        assertThrows(IllegalArgumentException.class, () -> SemanticVersion.parse("1.0.0-alpha..1"));
        assertThrows(IllegalArgumentException.class, () -> SemanticVersion.parse("1.0.0+"));
        assertThrows(IllegalArgumentException.class, () -> SemanticVersion.of(-1, 0, 0));
    }

    @Test
    void implementsSemVer2PrecedenceRules() {
        List<String> ordered = List.of(
                "1.0.0-alpha",
                "1.0.0-alpha.1",
                "1.0.0-alpha.beta",
                "1.0.0-beta",
                "1.0.0-beta.2",
                "1.0.0-beta.11",
                "1.0.0-rc.1",
                "1.0.0"
        );
        for (int i = 0; i < ordered.size(); i++) {
            SemanticVersion current = SemanticVersion.parse(ordered.get(i));
            assertEquals(0, current.compareTo(SemanticVersion.parse(ordered.get(i))));
            for (int j = i + 1; j < ordered.size(); j++) {
                SemanticVersion higher = SemanticVersion.parse(ordered.get(j));
                assertTrue(current.compareTo(higher) < 0, current + " should be < " + higher);
                assertTrue(higher.compareTo(current) > 0, higher + " should be > " + current);
            }
        }

        SemanticVersion buildA = SemanticVersion.parse("1.2.3-SNAPSHOT+git.abc");
        SemanticVersion buildB = SemanticVersion.parse("1.2.3-SNAPSHOT+git.def");
        assertEquals(0, buildA.compareTo(buildB));
        assertTrue(buildA.isSamePrecedence(buildB));
    }

    @Test
    void checksCompatibilityAndBumpHelpers() {
        SemanticVersion v123 = SemanticVersion.parse("1.2.3");
        assertTrue(v123.isCompatibleWith(SemanticVersion.parse("1.0.0")));
        assertTrue(v123.isCompatibleWith(SemanticVersion.parse("1.2.3")));
        assertFalse(v123.isCompatibleWith(SemanticVersion.parse("1.3.0")));
        assertFalse(v123.isCompatibleWith(SemanticVersion.parse("2.0.0")));
        assertFalse(SemanticVersion.parse("2.0.0").isCompatibleWith(SemanticVersion.parse("1.0.0")));

        // Zero-major versions require identical minor version
        SemanticVersion v015 = SemanticVersion.parse("0.1.5");
        assertTrue(v015.isCompatibleWith(SemanticVersion.parse("0.1.0")));
        assertTrue(v015.isCompatibleWith(SemanticVersion.parse("0.1.0-SNAPSHOT")));
        assertFalse(v015.isCompatibleWith(SemanticVersion.parse("0.2.0")));
        assertFalse(SemanticVersion.parse("0.2.0").isCompatibleWith(SemanticVersion.parse("0.1.0")));

        assertEquals(SemanticVersion.of(1, 2, 4), v123.nextPatch());
        assertEquals(SemanticVersion.of(1, 3, 0), v123.nextMinor());
        assertEquals(SemanticVersion.of(2, 0, 0), v123.nextMajor());

        SemanticVersion snapshot = SemanticVersion.parse("0.1.0-SNAPSHOT");
        assertEquals(SemanticVersion.of(0, 1, 0), snapshot.nextPatch());
        assertEquals(SemanticVersion.of(0, 2, 0), snapshot.nextMinor());
        assertEquals(SemanticVersion.of(1, 0, 0), snapshot.nextMajor());
    }

    @Test
    void serializesJsonAndResolvesSdkVersion() throws Exception {
        SemanticVersion v = SemanticVersion.parse("1.4.2-rc.1+42");
        String json = MAPPER.writeValueAsString(v);
        assertEquals("\"1.4.2-rc.1+42\"", json);
        assertEquals(v, MAPPER.readValue(json, SemanticVersion.class));

        VersionInfo info = SdkVersion.info();
        assertEquals(SdkVersion.COMPONENT, info.component());
        assertEquals(SdkVersion.versionString(), info.version());
        assertEquals(SdkVersion.current(), info.toSemanticVersion());

        String infoJson = MAPPER.writeValueAsString(info);
        VersionInfo roundTrip = MAPPER.readValue(infoJson, VersionInfo.class);
        assertEquals(info, roundTrip);
        assertNotNull(SdkVersion.current());
        assertTrue(SdkVersion.isCompatibleWith(SdkVersion.current()));
    }
}
