package org.reldb.datasheet.app;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.sdk.CellUri;
import org.reldb.datasheet.util.GroupPathSupport;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Definition of a standalone or deployable Datasheet application.
 *
 * <p>Every application specifies an initial {@code homeFormId} and exposes selected forms and
 * summary reports with no design/workbench edit functionality.</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ApplicationDefinition(
        @JsonProperty("id") String id,
        @JsonProperty("name") String name,
        @JsonProperty("description") String description,
        @JsonProperty("version") String version,
        @JsonProperty("homeFormId") String homeFormId,
        @JsonProperty("formIds") List<String> formIds,
        @JsonProperty("reportIds") List<String> reportIds,
        @JsonProperty("showNavigation") Boolean showNavigation,
        @JsonProperty("readOnly") Boolean readOnly,
        @JsonProperty("properties") Map<String, Object> properties,
        @JsonProperty("icon") String icon,
        @JsonProperty("versionBumpMode") String versionBumpMode,
        @JsonProperty("lastReleasedVersion") String lastReleasedVersion,
        @JsonProperty("releases") List<ApplicationRelease> releases,
        @JsonProperty("createdAt") String createdAt,
        @JsonProperty("updatedAt") String updatedAt,
        @JsonProperty("group") String group) {

    private static final int MAX_RELEASES = 200;
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    @JsonCreator
    public ApplicationDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Application id must not be blank");
        }
        id = normalizeId(id);
        if (!SAFE_ID.matcher(id).matches()) {
            throw new IllegalArgumentException(
                    "Invalid application id '" + id + "' (expected alphanumeric/._- starting with alphanumeric)");
        }
        if (homeFormId == null || homeFormId.isBlank()) {
            throw new IllegalArgumentException("Application homeFormId must not be blank");
        }
        homeFormId = FormDefinition.normalizeId(homeFormId);
        if (homeFormId.isBlank()) {
            throw new IllegalArgumentException("Application homeFormId must not be blank");
        }
        name = (name == null || name.isBlank()) ? id : name.trim();
        description = (description == null || description.isBlank()) ? null : description.trim();
        version = (version == null || version.isBlank()) ? "1.0.0" : version.trim();
        formIds = normalizeFormIds(formIds);
        reportIds = normalizeReportIds(reportIds);
        showNavigation = showNavigation == null ? Boolean.TRUE : showNavigation;
        readOnly = readOnly == null ? Boolean.FALSE : readOnly;
        properties = (properties == null || properties.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
        icon = ApplicationIconSupport.normalizeAndValidateIconDataUri(icon);
        versionBumpMode = ApplicationVersionSupport.normalizeVersionBumpMode(versionBumpMode);
        lastReleasedVersion = (lastReleasedVersion == null || lastReleasedVersion.isBlank())
                ? null
                : lastReleasedVersion.trim();
        releases = (releases == null || releases.isEmpty())
                ? List.of()
                : List.copyOf(releases.stream().filter(Objects::nonNull).toList());
        String now = Instant.now().toString();
        createdAt = (createdAt == null || createdAt.isBlank()) ? now : createdAt.trim();
        updatedAt = (updatedAt == null || updatedAt.isBlank()) ? now : updatedAt.trim();
        group = GroupPathSupport.normalizeGroup(group);
    }

    public ApplicationDefinition(
            String id,
            String name,
            String description,
            String version,
            String homeFormId,
            List<String> formIds,
            List<String> reportIds,
            Boolean showNavigation,
            Boolean readOnly,
            Map<String, Object> properties,
            String icon,
            String versionBumpMode,
            String lastReleasedVersion,
            List<ApplicationRelease> releases,
            String createdAt,
            String updatedAt) {
        this(id, name, description, version, homeFormId, formIds, reportIds, showNavigation, readOnly, properties,
                icon, versionBumpMode, lastReleasedVersion, releases, createdAt, updatedAt, null);
    }

    public ApplicationDefinition(
            String id,
            String name,
            String description,
            String version,
            String homeFormId,
            List<String> formIds,
            Boolean showNavigation,
            Boolean readOnly,
            Map<String, Object> properties) {
        this(id, name, description, version, homeFormId, formIds, List.of(), showNavigation, readOnly, properties,
                null, null, null, List.of(), null, null);
    }

    public ApplicationDefinition(
            String id,
            String name,
            String description,
            String version,
            String homeFormId,
            List<String> formIds,
            Boolean showNavigation,
            Boolean readOnly,
            Map<String, Object> properties,
            String createdAt,
            String updatedAt) {
        this(id, name, description, version, homeFormId, formIds, List.of(), showNavigation, readOnly, properties,
                null, null, null, List.of(), createdAt, updatedAt);
    }

    public ApplicationDefinition(
            String id,
            String name,
            String description,
            String version,
            String homeFormId,
            List<String> formIds,
            Boolean showNavigation,
            Boolean readOnly,
            Map<String, Object> properties,
            String icon,
            String createdAt,
            String updatedAt) {
        this(id, name, description, version, homeFormId, formIds, List.of(), showNavigation, readOnly, properties,
                icon, null, null, List.of(), createdAt, updatedAt);
    }

    public ApplicationDefinition(
            String id,
            String name,
            String description,
            String version,
            String homeFormId,
            List<String> formIds,
            Boolean showNavigation,
            Boolean readOnly,
            Map<String, Object> properties,
            String icon,
            String versionBumpMode,
            String lastReleasedVersion,
            List<ApplicationRelease> releases,
            String createdAt,
            String updatedAt) {
        this(id, name, description, version, homeFormId, formIds, List.of(), showNavigation, readOnly, properties,
                icon, versionBumpMode, lastReleasedVersion, releases, createdAt, updatedAt);
    }

    public static String normalizeId(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.toLowerCase(Locale.ROOT).startsWith(CellUri.APP_PREFIX)
                ? trimmed.substring(CellUri.APP_PREFIX.length()).trim()
                : trimmed;
    }

    private static List<String> normalizeFormIds(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String item : raw) {
            if (item == null || item.isBlank()) {
                continue;
            }
            String norm = FormDefinition.normalizeId(item);
            if (!norm.isEmpty() && seen.add(norm.toLowerCase(Locale.ROOT))) {
                out.add(norm);
            }
        }
        return List.copyOf(out);
    }

    private static List<String> normalizeReportIds(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String item : raw) {
            if (item == null || item.isBlank()) {
                continue;
            }
            String norm = ReportDefinition.normalizeId(item);
            if (!norm.isEmpty() && seen.add(norm.toLowerCase(Locale.ROOT))) {
                out.add(norm);
            }
        }
        return List.copyOf(out);
    }

    @JsonIgnore
    public String fullDatasourceId() {
        return CellUri.APP_PREFIX + id;
    }

    @JsonIgnore
    public boolean isShowNavigation() {
        return !Boolean.FALSE.equals(showNavigation);
    }

    @JsonIgnore
    public boolean isReadOnly() {
        return Boolean.TRUE.equals(readOnly);
    }

    @JsonIgnore
    public boolean hasIcon() {
        return icon != null && !icon.isBlank();
    }

    @JsonIgnore
    public String effectiveVersionBumpMode() {
        return ApplicationVersionSupport.normalizeVersionBumpMode(versionBumpMode);
    }

    /**
     * Returns the ordered list of navigable form IDs, always ensuring {@link #homeFormId()} is included.
     */
    @JsonIgnore
    public List<String> effectiveNavigableFormIds() {
        if (formIds.isEmpty()) {
            return List.of(homeFormId);
        }
        boolean containsHome = formIds.stream().anyMatch(f -> f.equalsIgnoreCase(homeFormId));
        if (containsHome) {
            return formIds;
        }
        List<String> combined = new ArrayList<>(formIds.size() + 1);
        combined.add(homeFormId);
        combined.addAll(formIds);
        return Collections.unmodifiableList(combined);
    }

    /**
     * Returns the ordered list of navigable summary report IDs configured on this application.
     */
    @JsonIgnore
    public List<String> effectiveNavigableReportIds() {
        return reportIds;
    }

    public ApplicationDefinition withId(String updatedId) {
        return new ApplicationDefinition(
                updatedId, name, description, version, homeFormId, formIds, reportIds,
                showNavigation, readOnly, properties, icon,
                versionBumpMode, lastReleasedVersion, releases,
                createdAt, Instant.now().toString(), group);
    }

    public ApplicationDefinition withGroup(String updatedGroup) {
        return new ApplicationDefinition(
                id, name, description, version, homeFormId, formIds, reportIds,
                showNavigation, readOnly, properties, icon,
                versionBumpMode, lastReleasedVersion, releases,
                createdAt, Instant.now().toString(), updatedGroup);
    }

    public ApplicationDefinition withHomeFormId(String updatedHomeFormId) {
        return new ApplicationDefinition(
                id, name, description, version, updatedHomeFormId, formIds, reportIds,
                showNavigation, readOnly, properties, icon,
                versionBumpMode, lastReleasedVersion, releases,
                createdAt, Instant.now().toString(), group);
    }

    public ApplicationDefinition withFormIds(List<String> updatedFormIds) {
        return new ApplicationDefinition(
                id, name, description, version, homeFormId, updatedFormIds, reportIds,
                showNavigation, readOnly, properties, icon,
                versionBumpMode, lastReleasedVersion, releases,
                createdAt, Instant.now().toString(), group);
    }

    public ApplicationDefinition withReportIds(List<String> updatedReportIds) {
        return new ApplicationDefinition(
                id, name, description, version, homeFormId, formIds, updatedReportIds,
                showNavigation, readOnly, properties, icon,
                versionBumpMode, lastReleasedVersion, releases,
                createdAt, Instant.now().toString(), group);
    }

    public ApplicationDefinition withIcon(String updatedIcon) {
        return new ApplicationDefinition(
                id, name, description, version, homeFormId, formIds, reportIds,
                showNavigation, readOnly, properties, updatedIcon,
                versionBumpMode, lastReleasedVersion, releases,
                createdAt, Instant.now().toString(), group);
    }

    public ApplicationDefinition withVersion(String nextVersion) {
        return withVersionAndRelease(nextVersion, null);
    }

    public ApplicationDefinition withVersionAndRelease(String nextVersion, ApplicationRelease release) {
        String targetVer = (nextVersion == null || nextVersion.isBlank()) ? version : nextVersion.trim();
        List<ApplicationRelease> nextReleases;
        if (release == null) {
            nextReleases = releases;
        } else {
            List<ApplicationRelease> combined = new ArrayList<>(releases.size() + 1);
            combined.addAll(releases);
            combined.add(release);
            if (combined.size() > MAX_RELEASES) {
                combined = combined.subList(combined.size() - MAX_RELEASES, combined.size());
            }
            nextReleases = List.copyOf(combined);
        }
        String nextLastRel = release != null ? targetVer : lastReleasedVersion;
        return new ApplicationDefinition(
                id, name, description, targetVer, homeFormId, formIds, reportIds,
                showNavigation, readOnly, properties, icon,
                versionBumpMode, nextLastRel, nextReleases,
                createdAt, Instant.now().toString(), group);
    }
}
