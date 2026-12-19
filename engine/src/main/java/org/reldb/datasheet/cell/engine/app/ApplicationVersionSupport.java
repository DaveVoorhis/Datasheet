package org.reldb.datasheet.cell.engine.app;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SemVer-first version parsing, incrementing, and release-policy helpers for Datasheet applications.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ApplicationVersionSupport {

    public static final String DEFAULT_VERSION = "1.0.0";
    public static final String MODE_MANUAL = "manual";
    public static final String MODE_PATCH = "patch";
    public static final String MODE_MINOR = "minor";
    public static final String MODE_MAJOR = "major";
    public static final String BUMP_AUTO = "auto";
    public static final String BUMP_NONE = "none";

    private static final Pattern SEMVER = Pattern.compile("^([vV]?)(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(?:-((?:0|[1-9]\\d*|\\d*[A-Za-z-][0-9A-Za-z-]*)(?:\\.(?:0|[1-9]\\d*|\\d*[A-Za-z-][0-9A-Za-z-]*))*))?(?:\\+([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?$");
    private static final Pattern TWO_PART = Pattern.compile("^([vV]?)(0|[1-9]\\d*)\\.(0|[1-9]\\d*)$");
    private static final Pattern TRAILING_INT = Pattern.compile("^(.*?)(\\d+)$");

    /**
     * Resolved target version for a release or artifact export operation.
     */
    public record VersionResolution(
            String previousVersion,
            String targetVersion,
            boolean bumped) {
    }

    public static String normalizeVersionBumpMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return MODE_MANUAL;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        return switch (norm) {
            case MODE_MANUAL, BUMP_NONE, "off" -> MODE_MANUAL;
            case MODE_PATCH, MODE_MINOR, MODE_MAJOR -> norm;
            default -> throw new IllegalArgumentException(
                    "Unsupported versionBumpMode '" + raw + "' (expected manual, patch, minor, or major)");
        };
    }

    public static String normalizeRequestedBump(String raw, String defaultMode) {
        String effectiveDefault = (defaultMode == null || defaultMode.isBlank())
                ? MODE_MANUAL
                : normalizeVersionBumpMode(defaultMode);
        if (raw == null || raw.isBlank()) {
            return effectiveDefault;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        return switch (norm) {
            case BUMP_AUTO -> effectiveDefault;
            case BUMP_NONE, MODE_MANUAL, "off" -> BUMP_NONE;
            case MODE_PATCH, MODE_MINOR, MODE_MAJOR -> norm;
            default -> throw new IllegalArgumentException(
                    "Unsupported version bump '" + raw + "' (expected auto, none, patch, minor, or major)");
        };
    }

    public static String normalizeVersionString(String raw) {
        return (raw == null || raw.isBlank()) ? DEFAULT_VERSION : raw.trim();
    }

    public static String bumpVersion(String currentVersion, String level) {
        String current = normalizeVersionString(currentVersion);
        if (level == null || level.isBlank()) {
            return current;
        }
        String normLevel = level.trim().toLowerCase(Locale.ROOT);
        if (BUMP_NONE.equals(normLevel) || MODE_MANUAL.equals(normLevel)) {
            return current;
        }
        if (!MODE_PATCH.equals(normLevel) && !MODE_MINOR.equals(normLevel) && !MODE_MAJOR.equals(normLevel)) {
            throw new IllegalArgumentException(
                    "Unsupported bump level '" + level + "' (expected patch, minor, or major)");
        }

        Matcher semver = SEMVER.matcher(current);
        if (semver.matches()) {
            String prefix = semver.group(1);
            BigInteger major = new BigInteger(semver.group(2));
            BigInteger minor = new BigInteger(semver.group(3));
            BigInteger patch = new BigInteger(semver.group(4));
            String prePart = semver.group(5);

            if (prePart != null && !prePart.isEmpty()) {
                if (MODE_PATCH.equals(normLevel)) {
                    Matcher preDigits = TRAILING_INT.matcher(prePart);
                    if (preDigits.matches()) {
                        return prefix + major + "." + minor + "." + patch
                                + "-" + preDigits.group(1) + incrementDigits(preDigits.group(2));
                    }
                    return prefix + major + "." + minor + "." + patch;
                }
                if (MODE_MINOR.equals(normLevel)) {
                    return prefix + major + "." + minor.add(BigInteger.ONE) + ".0";
                }
                return prefix + major.add(BigInteger.ONE) + ".0.0";
            }

            return switch (normLevel) {
                case MODE_PATCH -> prefix + major + "." + minor + "." + patch.add(BigInteger.ONE);
                case MODE_MINOR -> prefix + major + "." + minor.add(BigInteger.ONE) + ".0";
                case MODE_MAJOR -> prefix + major.add(BigInteger.ONE) + ".0.0";
                default -> current;
            };
        }

        Matcher twoPart = TWO_PART.matcher(current);
        if (twoPart.matches()) {
            String prefix = twoPart.group(1);
            BigInteger major = new BigInteger(twoPart.group(2));
            BigInteger minor = new BigInteger(twoPart.group(3));
            if (MODE_MAJOR.equals(normLevel)) {
                return prefix + major.add(BigInteger.ONE) + ".0";
            }
            return prefix + major + "." + minor.add(BigInteger.ONE);
        }

        Matcher trailing = TRAILING_INT.matcher(current);
        if (trailing.matches()) {
            return trailing.group(1) + incrementDigits(trailing.group(2));
        }

        return current + ".1";
    }

    /**
     * Resolves the target release version using the smart {@code lastReleasedVersion} guard:
     * unreleased versions (no prior release or manual pre-bump) ship as-is unless {@code forceBump} is true.
     */
    public static VersionResolution resolveNextVersion(
            String currentVersion,
            String lastReleasedVersion,
            String bumpLevel,
            String explicitVersion,
            boolean forceBump) {
        String current = normalizeVersionString(currentVersion);
        if (explicitVersion != null && !explicitVersion.isBlank()) {
            String target = explicitVersion.trim();
            if (!SEMVER.matcher(target).matches() && !TWO_PART.matcher(target).matches()) {
                throw new IllegalArgumentException(
                        "Invalid version '" + target + "' (expected SemVer such as 1.0.0 or 1.2.3-beta.1)");
            }
            return new VersionResolution(current, target, !target.equals(current));
        }
        String normBump = normalizeRequestedBump(bumpLevel, MODE_PATCH);
        if (BUMP_NONE.equals(normBump) || MODE_MANUAL.equals(normBump)) {
            return new VersionResolution(current, current, false);
        }
        String lastRel = (lastReleasedVersion == null || lastReleasedVersion.isBlank())
                ? null
                : lastReleasedVersion.trim();
        if (!forceBump && !current.equals(lastRel)) {
            return new VersionResolution(current, current, false);
        }
        String target = bumpVersion(current, normBump);
        return new VersionResolution(current, target, !target.equals(current));
    }

    public static Map<String, String> previewNextVersions(
            String currentVersion,
            String lastReleasedVersion,
            String configuredBumpMode) {
        String current = normalizeVersionString(currentVersion);
        String configured = normalizeVersionBumpMode(configuredBumpMode);
        String autoLevel = MODE_MANUAL.equals(configured) ? MODE_PATCH : configured;
        VersionResolution autoRes = resolveNextVersion(current, lastReleasedVersion, autoLevel, null, false);

        Map<String, String> out = new LinkedHashMap<>();
        out.put("auto", autoRes.targetVersion());
        out.put("patch", bumpVersion(current, MODE_PATCH));
        out.put("minor", bumpVersion(current, MODE_MINOR));
        out.put("major", bumpVersion(current, MODE_MAJOR));
        out.put("current", current);
        return out;
    }

    private static String incrementDigits(String digits) {
        BigInteger next = new BigInteger(digits).add(BigInteger.ONE);
        String str = next.toString();
        if (digits.length() > str.length() && digits.startsWith("0")) {
            return "0".repeat(digits.length() - str.length()) + str;
        }
        return str;
    }
}
