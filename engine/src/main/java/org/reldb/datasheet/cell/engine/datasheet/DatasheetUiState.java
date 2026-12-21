package org.reldb.datasheet.cell.engine.datasheet;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Per-Datasheet persisted workbench UI state (stored in {@code ui-state.json}
 * alongside {@code manifest.json}, keyed by IAM principal subject so user navigation
 * state stays separate from portable Datasheet definitions and app bundles).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record DatasheetUiState(
        @JsonProperty("lastViews") Map<String, LastViewEntry> lastViews) {

    public static final int MAX_VIEW_PARAMS = 64;

    public static final Set<String> ALLOWED_KINDS = Set.of(
            "sql", "derived", "update", "rest", "rest-ops", "ds", "prog", "file", "git",
            "exposed", "endpoints", "system", "form", "form-ds", "app", "app-ds",
            "report", "report-ds", "hook", "erd");

    @JsonCreator
    public DatasheetUiState {
        if (lastViews == null || lastViews.isEmpty()) {
            lastViews = Map.of();
        } else {
            Map<String, LastViewEntry> cleaned = new LinkedHashMap<>();
            for (Map.Entry<String, LastViewEntry> entry : lastViews.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) {
                    continue;
                }
                cleaned.put(entry.getKey().trim(), entry.getValue());
            }
            lastViews = cleaned.isEmpty() ? Map.of() : Collections.unmodifiableMap(cleaned);
        }
    }

    public static DatasheetUiState empty() {
        return new DatasheetUiState(Map.of());
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LastViewEntry(
            @JsonProperty("view") LastDisplayedView view,
            @JsonProperty("updatedAt") long updatedAt) {

        @JsonCreator
        public LastViewEntry {
            updatedAt = Math.max(0L, updatedAt);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LastDisplayedView(
            @JsonProperty("kind") String kind,
            @JsonProperty("id") String id,
            @JsonProperty("table") String table,
            @JsonProperty("txtViewMode") String txtViewMode,
            @JsonProperty("viewParams") Map<String, String> viewParams) {

        @JsonCreator
        public LastDisplayedView {
            if (kind == null || kind.isBlank()) {
                throw new IllegalArgumentException("view.kind must not be blank");
            }
            kind = kind.trim().toLowerCase(Locale.ROOT);
            if (!ALLOWED_KINDS.contains(kind)) {
                throw new IllegalArgumentException("Unsupported view kind: " + kind);
            }

            id = trimToNull(id);
            table = trimToNull(table);
            if ("endpoints".equals(kind)) {
                if (id == null) {
                    id = "cell:system";
                }
                if (table == null) {
                    table = "Endpoints";
                }
            } else if (id == null) {
                throw new IllegalArgumentException("view.id must not be blank");
            }

            txtViewMode = trimToNull(txtViewMode);
            if (!"file".equals(kind)) {
                txtViewMode = null;
            } else if (txtViewMode != null) {
                txtViewMode = txtViewMode.toUpperCase(Locale.ROOT);
                if (!"ROWS".equals(txtViewMode) && !"TEXT".equals(txtViewMode)) {
                    throw new IllegalArgumentException("Unsupported txtViewMode: " + txtViewMode);
                }
            }

            if (viewParams == null || viewParams.isEmpty()) {
                viewParams = null;
            } else {
                Map<String, String> normalizedParams = new LinkedHashMap<>();
                for (Map.Entry<String, String> entry : viewParams.entrySet()) {
                    String k = trimToNull(entry.getKey());
                    String v = trimToNull(entry.getValue());
                    if (k == null || v == null) {
                        continue;
                    }
                    normalizedParams.put(k, v);
                    if (normalizedParams.size() >= MAX_VIEW_PARAMS) {
                        break;
                    }
                }
                viewParams = normalizedParams.isEmpty() ? null : Collections.unmodifiableMap(normalizedParams);
            }
        }

        private static String trimToNull(String value) {
            if (value == null) {
                return null;
            }
            String trimmed = value.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
    }
}
