package org.reldb.datasheet.cell.engine;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.cell.sdk.SdkVersion;
import org.reldb.datasheet.cell.sdk.SemanticVersion;
import org.reldb.datasheet.cell.sdk.VersionInfo;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Exposes the runtime SemVer 2.0.0 version of the Datasheet Cell Engine ({@code datasheet-engine})
 * together with the loaded Datasheet Cell SDK ({@code datasheet-sdk}) version.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class EngineVersion {

    public static final String COMPONENT = "datasheet-engine";
    public static final String RESOURCE_PATH = "META-INF/datasheet-engine-version.properties";
    public static final String POM_PROPERTIES_PATH = "META-INF/maven/org.reldb.datasheet/datasheet-engine/pom.properties";
    public static final String FALLBACK_VERSION = SdkVersion.FALLBACK_VERSION;

    private static final SemanticVersion CURRENT = SdkVersion.resolveVersion(
            EngineVersion.class.getClassLoader(),
            RESOURCE_PATH,
            POM_PROPERTIES_PATH,
            EngineVersion.class.getPackage(),
            FALLBACK_VERSION);

    public static SemanticVersion current() {
        return CURRENT;
    }

    public static String versionString() {
        return CURRENT.toString();
    }

    public static VersionInfo engineInfo() {
        return VersionInfo.of(COMPONENT, CURRENT);
    }

    public static VersionInfo sdkInfo() {
        return SdkVersion.info();
    }

    /**
     * Checks SemVer 2.0.0 compatibility between the running Cell Engine and loaded SDK.
     */
    public static boolean isSdkCompatible() {
        SemanticVersion engine = CURRENT;
        SemanticVersion sdk = SdkVersion.current();
        if (!SdkVersion.isCompatibleWith(sdk)) {
            return false;
        }
        if (engine.major() != sdk.major()) {
            return false;
        }
        return engine.major() > 0 || engine.minor() == sdk.minor();
    }

    /**
     * Builds the structured version payload returned by {@code /api/v1/version},
     * {@code /api/v1/cell/info}, and MCP discovery responses.
     */
    public static Map<String, Object> toMetadataMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("engineVersion", versionString());
        map.put("sdkVersion", SdkVersion.versionString());
        map.put("engine", engineInfo());
        map.put("sdk", sdkInfo());
        map.put("sdkCompatible", isSdkCompatible());
        return map;
    }
}
