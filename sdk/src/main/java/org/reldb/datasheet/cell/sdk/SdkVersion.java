package org.reldb.datasheet.cell.sdk;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.Properties;

/**
 * Exposes the runtime SemVer 2.0.0 version of the Datasheet Cell SDK ({@code datasheet-sdk}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SdkVersion {

    public static final String COMPONENT = "datasheet-sdk";
    public static final String RESOURCE_PATH = "META-INF/datasheet-sdk-version.properties";
    public static final String POM_PROPERTIES_PATH = "META-INF/maven/org.reldb.datasheet/datasheet-sdk/pom.properties";
    public static final String FALLBACK_VERSION = "0.1.0-SNAPSHOT";

    private static final SemanticVersion CURRENT = resolveVersion(
            SdkVersion.class.getClassLoader(),
            RESOURCE_PATH,
            POM_PROPERTIES_PATH,
            SdkVersion.class.getPackage(),
            FALLBACK_VERSION);

    public static SemanticVersion current() {
        return CURRENT;
    }

    public static String versionString() {
        return CURRENT.toString();
    }

    public static VersionInfo info() {
        return VersionInfo.of(COMPONENT, CURRENT);
    }

    public static boolean isCompatibleWith(SemanticVersion required) {
        return CURRENT.isCompatibleWith(required);
    }

    /**
     * Resolves a component's {@link SemanticVersion} from filtered classpath metadata,
     * JAR manifest {@code Implementation-Version}, Maven {@code pom.properties}, or fallback.
     */
    public static SemanticVersion resolveVersion(
            ClassLoader classLoader,
            String resourcePath,
            String pomPropertiesPath,
            Package pkg,
            String fallback) {
        ClassLoader loader = classLoader != null ? classLoader : Thread.currentThread().getContextClassLoader();
        Optional<SemanticVersion> fromResource = readVersionProperty(loader, resourcePath);
        if (fromResource.isPresent()) {
            return fromResource.get();
        }
        if (pkg != null) {
            String impl = pkg.getImplementationVersion();
            Optional<SemanticVersion> fromPkg = parseResolvedVersion(impl);
            if (fromPkg.isPresent()) {
                return fromPkg.get();
            }
        }
        return readVersionProperty(loader, pomPropertiesPath)
                .orElseGet(() -> SemanticVersion.parseLenient(fallback));
    }

    private static Optional<SemanticVersion> readVersionProperty(ClassLoader loader, String path) {
        if (loader == null || path == null || path.isBlank()) {
            return Optional.empty();
        }
        try (InputStream in = loader.getResourceAsStream(path)) {
            if (in == null) {
                return Optional.empty();
            }
            Properties props = new Properties();
            props.load(in);
            return parseResolvedVersion(props.getProperty("version"));
        } catch (IOException ignored) {
            return Optional.empty();
        }
    }

    private static Optional<SemanticVersion> parseResolvedVersion(String raw) {
        if (raw == null || raw.isBlank() || raw.contains("${")) {
            return Optional.empty();
        }
        return SemanticVersion.tryParse(raw);
    }
}
