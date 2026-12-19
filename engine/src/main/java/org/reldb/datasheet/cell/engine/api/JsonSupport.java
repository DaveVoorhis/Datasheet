package org.reldb.datasheet.cell.engine.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.RoutingContext;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared Jackson serialization and content-negotiated HTTP response helpers
 * (JSON by default, plus binary CBOR and MessagePack when requested).
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JsonSupport {

    public static final ObjectMapper MAPPER = PayloadCodec.JSON_MAPPER;

    public static void sendJson(RoutingContext ctx, int statusCode, Object payload) {
        if (ctx.response().ended() || ctx.response().closed()) {
            return;
        }
        PayloadCodec.Format format = PayloadCodec.detectResponseFormat(ctx);
        try {
            byte[] encoded = PayloadCodec.encode(format, payload);
            if (!ctx.response().ended() && !ctx.response().closed()) {
                ctx.response()
                        .setStatusCode(statusCode)
                        .putHeader("Content-Type", format.contentType())
                        .end(Buffer.buffer(encoded));
            }
        } catch (Exception e) {
            log.error("Failed to serialize {} response (status={}): {}", format.formatName(), statusCode, e.getMessage(), e);
            if (!ctx.response().ended() && !ctx.response().closed()) {
                ctx.response()
                        .setStatusCode(500)
                        .putHeader("Content-Type", "application/json; charset=utf-8")
                        .end("{\"error\":\"Failed to serialize response\"}");
            }
        }
    }

    public static void sendError(RoutingContext ctx, int statusCode, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message == null ? "Unexpected error" : message);
        body.put("status", statusCode);
        sendJson(ctx, statusCode, body);
    }

    public static <T> T readBody(RoutingContext ctx, Class<T> type) throws Exception {
        byte[] bytes = PayloadCodec.readRawBytes(ctx);
        if (bytes.length == 0) {
            throw new IllegalArgumentException("Request body must not be empty");
        }
        return PayloadCodec.decode(PayloadCodec.detectRequestFormat(ctx), bytes, type);
    }

    public static JsonNode readBodyTree(RoutingContext ctx) throws Exception {
        byte[] bytes = PayloadCodec.readRawBytes(ctx);
        if (bytes.length == 0) {
            return MAPPER.createObjectNode();
        }
        return PayloadCodec.decodeTree(PayloadCodec.detectRequestFormat(ctx), bytes);
    }

    public static Map<String, Object> readBodyMap(RoutingContext ctx) throws Exception {
        byte[] bytes = PayloadCodec.readRawBytes(ctx);
        if (bytes.length == 0) {
            return Map.of();
        }
        return PayloadCodec.decode(PayloadCodec.detectRequestFormat(ctx), bytes, new TypeReference<>() {});
    }
}
