package org.reldb.datasheet.cell.engine.api;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.cell.engine.util.HttpEtagCache;

import java.net.http.HttpHeaders;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpEtagSupportTest {

    @Test
    void parsesValidAndRejectsInvalidEntityTags() {
        var strong = HttpEtagSupport.parseEntityTag("\"abc-123\"");
        assertTrue(strong.isPresent());
        assertFalse(strong.get().weak());
        assertEquals("abc-123", strong.get().opaqueTag());
        assertTrue(HttpEtagSupport.isStrongEtag("\"abc-123\""));

        var weak = HttpEtagSupport.parseEntityTag("W/\"abc-123\"");
        assertTrue(weak.isPresent());
        assertTrue(weak.get().weak());
        assertEquals("abc-123", weak.get().opaqueTag());
        assertFalse(HttpEtagSupport.isStrongEtag("W/\"abc-123\""));

        // Case-sensitive W/ prefix
        assertTrue(HttpEtagSupport.parseEntityTag("w/\"abc\"").isEmpty());
        // Must be quoted
        assertTrue(HttpEtagSupport.parseEntityTag("abc").isEmpty());
        // Inner quotes / control chars disallowed
        assertTrue(HttpEtagSupport.parseEntityTag("\"a\"b\"").isEmpty());
        assertTrue(HttpEtagSupport.parseEntityTag("\"a\nb\"").isEmpty());
    }

    @Test
    void strongAndWeakComparisonFollowRfc9110() {
        assertTrue(HttpEtagSupport.strongCompare("\"1\"", "\"1\""));
        assertFalse(HttpEtagSupport.strongCompare("\"1\"", "W/\"1\""));
        assertFalse(HttpEtagSupport.strongCompare("W/\"1\"", "W/\"1\""));
        assertFalse(HttpEtagSupport.strongCompare("\"1\"", "\"2\""));

        assertTrue(HttpEtagSupport.weakCompare("\"1\"", "\"1\""));
        assertTrue(HttpEtagSupport.weakCompare("\"1\"", "W/\"1\""));
        assertTrue(HttpEtagSupport.weakCompare("W/\"1\"", "W/\"1\""));
        assertFalse(HttpEtagSupport.weakCompare("\"1\"", "\"2\""));
    }

    @Test
    void parsesCommaSeparatedListsOutsideQuotes() {
        List<String> tokens = HttpEtagSupport.parseHeaderTokens(List.of(
                "\"a,b\", W/\"c,d\"",
                "\"e\""));
        assertEquals(List.of("\"a,b\"", "W/\"c,d\"", "\"e\""), tokens);
    }

    @Test
    void evaluatesIfNoneMatchAndIfMatch() {
        // If-None-Match uses weak comparison + wildcard
        assertTrue(HttpEtagSupport.matchesIfNoneMatch(List.of("\"abc\""), "\"abc\""));
        assertTrue(HttpEtagSupport.matchesIfNoneMatch(List.of("W/\"abc\""), "\"abc\""));
        assertTrue(HttpEtagSupport.matchesIfNoneMatch(List.of("\"other\", \"abc\""), "\"abc\""));
        assertTrue(HttpEtagSupport.matchesIfNoneMatch(List.of("*"), "\"abc\""));
        assertFalse(HttpEtagSupport.matchesIfNoneMatch(List.of("\"other\""), "\"abc\""));
        assertFalse(HttpEtagSupport.matchesIfNoneMatch(List.of(), "\"abc\""));

        // If-Match absent -> passes even when resource missing
        assertTrue(HttpEtagSupport.matchesIfMatch(List.of(), null));
        // If-Match present on missing resource -> fails even for *
        assertFalse(HttpEtagSupport.matchesIfMatch(List.of("*"), null));
        assertFalse(HttpEtagSupport.matchesIfMatch(List.of("\"abc\""), null));
        // If-Match uses strong comparison
        assertTrue(HttpEtagSupport.matchesIfMatch(List.of("\"abc\""), "\"abc\""));
        assertTrue(HttpEtagSupport.matchesIfMatch(List.of("*"), "\"abc\""));
        assertTrue(HttpEtagSupport.matchesIfMatch(List.of("\"x\", \"abc\""), "\"abc\""));
        assertFalse(HttpEtagSupport.matchesIfMatch(List.of("W/\"abc\""), "\"abc\""));
        assertFalse(HttpEtagSupport.matchesIfMatch(List.of("\"abc\""), "W/\"abc\""));
        assertFalse(HttpEtagSupport.matchesIfMatch(List.of("\"other\""), "\"abc\""));
        assertTrue(HttpEtagSupport.matchesIfMatch(Map.of("if-match", "\"abc\""), "\"abc\""));
        assertFalse(HttpEtagSupport.matchesIfMatch(Map.of("If-Match", "\"other\""), "\"abc\""));
    }

    @Test
    void formatSpecificPayloadEtagsAreDistinct() {
        byte[] bytes = "{\"x\":1}".getBytes();
        String jsonEtag = HttpEtagSupport.strongEtagForPayload(PayloadCodec.Format.JSON, bytes);
        String cborEtag = HttpEtagSupport.strongEtagForPayload(PayloadCodec.Format.CBOR, bytes);
        String mpEtag = HttpEtagSupport.strongEtagForPayload(PayloadCodec.Format.MSGPACK, bytes);
        assertEquals(HttpEtagSupport.strongEtagFromBytes(bytes), jsonEtag);
        assertNotEquals(jsonEtag, cborEtag);
        assertNotEquals(jsonEtag, mpEtag);
        assertTrue(cborEtag.endsWith("-cbor\""));
        assertTrue(mpEtag.endsWith("-msgpack\""));
        assertEquals("W/\"weak\"", HttpEtagSupport.suffixStrongEtag("W/\"weak\"", "-cbor"));
    }

    @Test
    void httpEtagCacheRespectsBoundsNoStoreAndPrefixInvalidation() {
        HttpEtagCache cache = new HttpEtagCache(2, 100);
        cache.put("svc|k1", "\"e1\"", "body1", Map.of("ETag", "\"e1\""));
        cache.put("svc|k2", "\"e2\"", "body2", Map.of("ETag", "\"e2\""));
        // Touch k1 so k2 is LRU
        assertNotNull(cache.get("svc|k1"));
        cache.put("other|k3", "\"e3\"", "body3", Map.of("ETag", "\"e3\""));
        assertEquals(2, cache.size());
        assertNull(cache.get("svc|k2"));
        assertNotNull(cache.get("svc|k1"));
        assertNotNull(cache.get("other|k3"));

        // no-store responses are never cached
        HttpHeaders noStoreHeaders = HttpHeaders.of(
                Map.of("ETag", List.of("\"e4\""), "Cache-Control", List.of("no-cache, no-store")),
                (_, _) -> true);
        cache.putIfNotNoStore("svc|k4", noStoreHeaders, "body4");
        assertNull(cache.get("svc|k4"));

        // Prefix invalidation clears only matching keys
        cache.invalidateByPrefix("svc|");
        assertNull(cache.get("svc|k1"));
        assertNotNull(cache.get("other|k3"));

        // Safe headers omit Set-Cookie and canonicalize ETag
        HttpHeaders mixed = HttpHeaders.of(
                Map.of("etag", List.of("\"t\""), "set-cookie", List.of("sid=1"), "x-test", List.of("a", "b")),
                (_, _) -> true);
        Map<String, String> safe = HttpEtagCache.extractSafeHeaders(mixed);
        assertEquals("\"t\"", safe.get("ETag"));
        assertEquals("a, b", safe.get("x-test"));
        assertFalse(safe.containsKey("set-cookie"));
    }
}
