package org.reldb.datasheet.cell.engine.catalog;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.cell.engine.api.JsonSupport;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Opaque URL-safe Base64 cursor token used for keyset SQL pagination, offset fallback pagination,
 * and upstream REST cursor forwarding.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record PageCursor(
        @JsonProperty("mode") String mode,
        @JsonProperty("dir") String dir,
        @JsonProperty("sortValue") Object sortValue,
        @JsonProperty("pkValue") Object pkValue,
        @JsonProperty("offset") Integer offset,
        @JsonProperty("token") String token) {

    public static final String MODE_KEYSET = "keyset";
    public static final String MODE_OFFSET = "offset";
    public static final String MODE_REMOTE = "remote";

    public static final String DIR_NEXT = "next";
    public static final String DIR_PREV = "prev";

    @JsonCreator
    public PageCursor {
    }

    public static PageCursor keyset(String dir, Object sortValue, Object pkValue) {
        return new PageCursor(MODE_KEYSET, dir, sortValue, pkValue, null, null);
    }

    public static PageCursor offset(int offset) {
        return new PageCursor(MODE_OFFSET, DIR_NEXT, null, null, Math.max(0, offset), null);
    }

    public static PageCursor remote(String token) {
        return new PageCursor(MODE_REMOTE, DIR_NEXT, null, null, null, token);
    }

    public String encode() {
        try {
            byte[] json = JsonSupport.MAPPER.writeValueAsBytes(this);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encode pagination cursor", e);
        }
    }

    public static PageCursor decode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(raw.trim());
            PageCursor cursor = JsonSupport.MAPPER.readValue(
                    new String(decoded, StandardCharsets.UTF_8), PageCursor.class);
            if (cursor.mode() == null || cursor.mode().isBlank()) {
                throw new IllegalArgumentException("Invalid cursor payload: missing mode");
            }
            return cursor;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed pagination cursor", e);
        }
    }
}
