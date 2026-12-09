package org.reldb.datasheet.cell.engine.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.vertx.ext.web.RoutingContext;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared Jackson serialization and HTTP JSON response helpers for Vert.x routes.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JsonSupport {

    public static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    public static void sendJson(RoutingContext ctx, int statusCode, Object payload) {
        try {
            String json = MAPPER.writeValueAsString(payload);
            ctx.response()
                    .setStatusCode(statusCode)
                    .putHeader("Content-Type", "application/json; charset=utf-8")
                    .end(json);
        } catch (Exception e) {
            ctx.response()
                    .setStatusCode(500)
                    .putHeader("Content-Type", "application/json; charset=utf-8")
                    .end("{\"error\":\"Failed to serialize response\"}");
        }
    }

    public static void sendError(RoutingContext ctx, int statusCode, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message == null ? "Unexpected error" : message);
        body.put("status", statusCode);
        sendJson(ctx, statusCode, body);
    }

    public static <T> T readBody(RoutingContext ctx, Class<T> type) throws Exception {
        String raw = ctx.body().asString();
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Request body must not be empty");
        }
        return MAPPER.readValue(raw, type);
    }
}
