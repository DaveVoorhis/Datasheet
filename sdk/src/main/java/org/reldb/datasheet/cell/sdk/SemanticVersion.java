package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.NonNull;

import java.math.BigInteger;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Immutable Semantic Versioning 2.0.0 representation ({@code MAJOR.MINOR.PATCH[-PRERELEASE][+BUILD]}).
 *
 * <p>{@link #compareTo(SemanticVersion)} implements exact SemVer 2.0.0 Section 11 precedence rules,
 * ignoring build metadata. {@link #isCompatibleWith(SemanticVersion)} checks backward compatibility
 * against a required minimum version (including strict {@code 0.y.z} minor equality).</p>
 */
public record SemanticVersion(
        int major,
        int minor,
        int patch,
        String preRelease,
        String buildMetadata) implements Comparable<SemanticVersion> {

    private static final Pattern STRICT_SEMVER = Pattern.compile(
            "^(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)"
                    + "(?:-((?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*)"
                    + "(?:\\.(?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?"
                    + "(?:\\+([0-9a-zA-Z-]+(?:\\.[0-9a-zA-Z-]+)*))?$");

    private static final Pattern IDENTIFIER_CHARS = Pattern.compile("^[0-9A-Za-z-]+$");
    private static final Pattern DIGITS_ONLY = Pattern.compile("^\\d+$");

    public SemanticVersion {
        if (major < 0 || minor < 0 || patch < 0) {
            throw new IllegalArgumentException("Version numbers must be non-negative: "
                    + major + "." + minor + "." + patch);
        }
        preRelease = normalizePreRelease(preRelease);
        buildMetadata = normalizeBuildMetadata(buildMetadata);
    }

    public static SemanticVersion of(int major, int minor, int patch) {
        return new SemanticVersion(major, minor, patch, null, null);
    }

    public static SemanticVersion of(int major, int minor, int patch, String preRelease, String buildMetadata) {
        return new SemanticVersion(major, minor, patch, preRelease, buildMetadata);
    }

    /**
     * Parses a strict SemVer 2.0.0 string (no leading {@code v} prefix).
     */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static SemanticVersion parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Semantic version string must not be blank");
        }
        String trimmed = raw.trim();
        Matcher matcher = STRICT_SEMVER.matcher(trimmed);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Invalid SemVer 2.0.0 version: '" + raw + "'");
        }
        int major = parsePart(matcher.group(1), raw);
        int minor = parsePart(matcher.group(2), raw);
        int patch = parsePart(matcher.group(3), raw);
        String pre = matcher.group(4);
        String build = matcher.group(5);
        return new SemanticVersion(major, minor, patch, pre, build);
    }

    /**
     * Parses a SemVer 2.0.0 string, optionally stripping a single leading {@code v} or {@code V}.
     */
    public static SemanticVersion parseLenient(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Semantic version string must not be blank");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > 1 && (trimmed.charAt(0) == 'v' || trimmed.charAt(0) == 'V')) {
            trimmed = trimmed.substring(1);
        }
        return parse(trimmed);
    }

    public static Optional<SemanticVersion> tryParse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(parseLenient(raw));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    public boolean isPreRelease() {
        return preRelease != null;
    }

    public String toCoreString() {
        return major + "." + minor + "." + patch;
    }

    public String toDisplayString() {
        return "v" + this;
    }

    public SemanticVersion withoutBuildMetadata() {
        return buildMetadata == null ? this : new SemanticVersion(major, minor, patch, preRelease, null);
    }

    /**
     * Returns the next major version ({@code (major + 1).0.0}), clearing pre-release and build metadata.
     */
    public SemanticVersion nextMajor() {
        return of(Math.addExact(major, 1), 0, 0);
    }

    /**
     * Returns the next minor version ({@code major.(minor + 1).0}), clearing pre-release and build metadata.
     */
    public SemanticVersion nextMinor() {
        return of(major, Math.addExact(minor, 1), 0);
    }

    /**
     * Graduates a pre-release version to {@code major.minor.patch}, or increments {@code patch} for stable releases.
     */
    public SemanticVersion nextPatch() {
        if (isPreRelease()) {
            return of(major, minor, patch);
        }
        return of(major, minor, Math.addExact(patch, 1));
    }

    /**
     * Returns {@code true} if both versions have identical SemVer 2.0.0 precedence (ignoring build metadata).
     */
    public boolean isSamePrecedence(SemanticVersion other) {
        return other != null && compareTo(other) == 0;
    }

    /**
     * Checks whether this version satisfies {@code required} under SemVer 2.0.0 compatibility rules:
     * <ul>
     *   <li>{@code 0.y.z}: requires same major {@code 0}, same minor {@code y}, and {@code this >= required}</li>
     *   <li>{@code >= 1.0.0}: requires same major and {@code this >= required}</li>
     * </ul>
     */
    public boolean isCompatibleWith(SemanticVersion required) {
        if (required == null) {
            return false;
        }
        if (major != required.major) {
            return false;
        }
        if (major == 0 && minor != required.minor) {
            return false;
        }
        return compareTo(required) >= 0;
    }

    @Override
    public int compareTo(@NonNull SemanticVersion other) {
        int cmp = Integer.compare(major, other.major);
        if (cmp != 0) {
            return cmp;
        }
        cmp = Integer.compare(minor, other.minor);
        if (cmp != 0) {
            return cmp;
        }
        cmp = Integer.compare(patch, other.patch);
        if (cmp != 0) {
            return cmp;
        }
        if (preRelease == null && other.preRelease == null) {
            return 0;
        }
        if (preRelease == null) {
            return 1;
        }
        if (other.preRelease == null) {
            return -1;
        }
        return comparePreRelease(preRelease, other.preRelease);
    }

    @JsonValue
    @Override
    @NonNull
    public String toString() {
        StringBuilder sb = new StringBuilder(16);
        sb.append(major).append('.').append(minor).append('.').append(patch);
        if (preRelease != null) {
            sb.append('-').append(preRelease);
        }
        if (buildMetadata != null) {
            sb.append('+').append(buildMetadata);
        }
        return sb.toString();
    }

    private static int parsePart(String token, String raw) {
        try {
            return Integer.parseInt(token);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Version component exceeds int range in '" + raw + "'", e);
        }
    }

    private static String normalizePreRelease(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (!raw.equals(raw.trim())) {
            throw new IllegalArgumentException("Invalid SemVer pre-release whitespace in '" + raw + "'");
        }
        String[] parts = raw.split("\\.", -1);
        for (String part : parts) {
            if (part.isEmpty() || !IDENTIFIER_CHARS.matcher(part).matches()) {
                throw new IllegalArgumentException("Invalid SemVer pre-release identifier in '" + raw + "'");
            }
            if (DIGITS_ONLY.matcher(part).matches() && part.length() > 1 && part.charAt(0) == '0') {
                throw new IllegalArgumentException(
                        "Numeric SemVer pre-release identifier must not have leading zeroes: '" + part + "'");
            }
        }
        return raw;
    }

    private static String normalizeBuildMetadata(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (!raw.equals(raw.trim())) {
            throw new IllegalArgumentException("Invalid SemVer build metadata whitespace in '" + raw + "'");
        }
        String[] parts = raw.split("\\.", -1);
        for (String part : parts) {
            if (part.isEmpty() || !IDENTIFIER_CHARS.matcher(part).matches()) {
                throw new IllegalArgumentException("Invalid SemVer build metadata identifier in '" + raw + "'");
            }
        }
        return raw;
    }

    private static int comparePreRelease(String a, String b) {
        String[] aParts = a.split("\\.", -1);
        String[] bParts = b.split("\\.", -1);
        int len = Math.min(aParts.length, bParts.length);
        for (int i = 0; i < len; i++) {
            String pa = aParts[i];
            String pb = bParts[i];
            boolean aNum = DIGITS_ONLY.matcher(pa).matches();
            boolean bNum = DIGITS_ONLY.matcher(pb).matches();
            if (aNum && bNum) {
                int numCmp = new BigInteger(pa).compareTo(new BigInteger(pb));
                if (numCmp != 0) {
                    return numCmp;
                }
            } else if (aNum) {
                return -1;
            } else if (bNum) {
                return 1;
            } else {
                int strCmp = pa.compareTo(pb);
                if (strCmp != 0) {
                    return strCmp;
                }
            }
        }
        return Integer.compare(aParts.length, bParts.length);
    }
}
