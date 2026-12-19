package org.reldb.datasheet.cell.engine.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.dataformat.cbor.CBORFactory;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.RoutingContext;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.Locale;

/**
 * Negotiates and encodes/decodes JSON, CBOR ({@code application/cbor}), and MessagePack
 * ({@code application/msgpack}) payloads for high-volume datasets and streaming frames.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PayloadCodec {

    public enum Format {
        JSON("json", "application/json; charset=utf-8"),
        CBOR("cbor", "application/cbor"),
        MSGPACK("msgpack", "application/msgpack");

        private final String name;
        private final String contentType;

        Format(String name, String contentType) {
            this.name = name;
            this.contentType = contentType;
        }

        public String formatName() {
            return name;
        }

        public String contentType() {
            return contentType;
        }
    }

    public static final ObjectMapper JSON_MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    public static final ObjectMapper CBOR_MAPPER = new ObjectMapper(new CBORFactory())
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    public static Format parseFormat(String raw) {
        if (raw == null || raw.isBlank()) {
            return Format.JSON;
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("cbor")) {
            return Format.CBOR;
        }
        if (lower.contains("msgpack") || lower.contains("messagepack")) {
            return Format.MSGPACK;
        }
        return Format.JSON;
    }

    public static Format detectResponseFormat(RoutingContext ctx) {
        if (ctx == null) {
            return Format.JSON;
        }
        String formatParam = ctx.queryParams().get("format");
        if (formatParam != null && !formatParam.isBlank()) {
            return parseFormat(formatParam);
        }
        String accept = ctx.request().getHeader("Accept");
        if (accept != null && !accept.isBlank()) {
            Format bestFormat = null;
            double bestQ = -1.0;
            for (String candidate : accept.split(",")) {
                String[] parts = candidate.split(";");
                String media = parts[0].trim().toLowerCase(Locale.ROOT);
                double q = 1.0;
                for (int i = 1; i < parts.length; i++) {
                    String p = parts[i].trim().toLowerCase(Locale.ROOT);
                    if (p.startsWith("q=")) {
                        try {
                            q = Double.parseDouble(p.substring(2).trim());
                        } catch (NumberFormatException ignored) {
                            q = 0.0;
                        }
                    }
                }
                if (q <= 0.0) {
                    continue;
                }
                Format fmt = switch (media) {
                    case "application/cbor" -> Format.CBOR;
                    case "application/msgpack", "application/x-msgpack", "application/vnd.msgpack" -> Format.MSGPACK;
                    case "application/json", "*/*" -> Format.JSON;
                    default -> null;
                };
                if (fmt != null && q > bestQ) {
                    bestQ = q;
                    bestFormat = fmt;
                }
            }
            if (bestFormat != null) {
                return bestFormat;
            }
        }
        return Format.JSON;
    }

    public static Format detectRequestFormat(RoutingContext ctx) {
        if (ctx == null) {
            return Format.JSON;
        }
        String contentType = ctx.request().getHeader("Content-Type");
        if (contentType != null && !contentType.isBlank()) {
            return parseFormat(contentType);
        }
        String formatParam = ctx.queryParams().get("format");
        if (formatParam != null && !formatParam.isBlank()) {
            return parseFormat(formatParam);
        }
        return Format.JSON;
    }

    public static ObjectMapper mapperFor(Format format) {
        return switch (format) {
            case CBOR -> CBOR_MAPPER;
            case MSGPACK, JSON -> JSON_MAPPER;
        };
    }

    public static byte[] encode(Format format, Object payload) throws Exception {
        if (format == Format.MSGPACK) {
            return MessagePackCodec.encode(payload);
        }
        return mapperFor(format).writeValueAsBytes(payload);
    }

    public static <T> T decode(Format format, byte[] bytes, Class<T> type) throws Exception {
        if (format == Format.MSGPACK) {
            JsonNode tree = MessagePackCodec.decodeTree(bytes);
            if (type == JsonNode.class) {
                return type.cast(tree);
            }
            return JSON_MAPPER.treeToValue(tree, type);
        }
        return mapperFor(format).readValue(bytes, type);
    }

    public static <T> T decode(Format format, byte[] bytes, TypeReference<T> typeRef) throws Exception {
        if (format == Format.MSGPACK) {
            return JSON_MAPPER.convertValue(MessagePackCodec.decodeTree(bytes), typeRef);
        }
        return mapperFor(format).readValue(bytes, typeRef);
    }

    public static JsonNode decodeTree(Format format, byte[] bytes) throws Exception {
        if (format == Format.MSGPACK) {
            return MessagePackCodec.decodeTree(bytes);
        }
        return mapperFor(format).readTree(bytes);
    }

    public static byte[] readRawBytes(RoutingContext ctx) {
        if (ctx == null || ctx.body() == null) {
            return new byte[0];
        }
        Buffer buf = ctx.body().buffer();
        return buf == null ? new byte[0] : buf.getBytes();
    }
}
