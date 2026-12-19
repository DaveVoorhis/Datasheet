package org.reldb.datasheet.cell.engine.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.BinaryNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.DoubleNode;
import com.fasterxml.jackson.databind.node.FloatNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.LongNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Dependency-free MessagePack encoder/decoder over Jackson {@link JsonNode} trees
 * with explicit recursion-depth and length-bounds validation.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class MessagePackCodec {

    private static final int MAX_DEPTH = 128;

    static byte[] encode(Object value) throws IOException {
        JsonNode tree = value instanceof JsonNode node ? node : PayloadCodec.JSON_MAPPER.valueToTree(value);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeNode(out, tree, 0);
        return out.toByteArray();
    }

    static JsonNode decodeTree(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) {
            return NullNode.getInstance();
        }
        Reader reader = new Reader(bytes);
        return reader.readNode(0);
    }

    private static void writeNode(ByteArrayOutputStream out, JsonNode node, int depth) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("MessagePack nesting depth exceeds maximum of " + MAX_DEPTH);
        }
        if (node == null || node.isNull() || node.isMissingNode()) {
            out.write(0xc0);
            return;
        }
        if (node.isBoolean()) {
            out.write(node.asBoolean() ? 0xc3 : 0xc2);
            return;
        }
        if (node.isIntegralNumber()) {
            BigInteger big = node.bigIntegerValue();
            if (big.bitLength() <= 63) {
                writeSignedLong(out, big.longValue());
            } else if (big.signum() >= 0 && big.bitLength() == 64) {
                out.write(0xcf);
                writeLongBE(out, big.longValue());
            } else {
                writeString(out, big.toString());
            }
            return;
        }
        if (node.isFloat()) {
            out.write(0xca);
            writeIntBE(out, Float.floatToRawIntBits(node.floatValue()));
            return;
        }
        if (node.isBigDecimal()) {
            java.math.BigDecimal bd = node.decimalValue();
            double d = bd.doubleValue();
            if (Double.isFinite(d) && java.math.BigDecimal.valueOf(d).compareTo(bd) == 0) {
                out.write(0xcb);
                writeLongBE(out, Double.doubleToRawLongBits(d));
            } else {
                writeString(out, bd.toPlainString());
            }
            return;
        }
        if (node.isFloatingPointNumber() || node.isNumber()) {
            out.write(0xcb);
            writeLongBE(out, Double.doubleToRawLongBits(node.doubleValue()));
            return;
        }
        if (node.isBinary()) {
            writeBinary(out, node.binaryValue());
            return;
        }
        if (node.isTextual()) {
            writeString(out, node.textValue());
            return;
        }
        if (node.isArray()) {
            int size = node.size();
            writeArrayHeader(out, size);
            for (JsonNode elem : node) {
                writeNode(out, elem, depth + 1);
            }
            return;
        }
        if (node.isObject()) {
            int size = node.size();
            writeMapHeader(out, size);
            for (Map.Entry<String, JsonNode> entry : node.properties()) {
                writeString(out, entry.getKey());
                writeNode(out, entry.getValue(), depth + 1);
            }
            return;
        }
        writeString(out, node.asText());
    }

    private static void writeSignedLong(ByteArrayOutputStream out, long v) {
        if (v >= 0) {
            if (v <= 0x7f) {
                out.write((int) v);
            } else if (v <= 0xff) {
                out.write(0xcc);
                out.write((int) v);
            } else if (v <= 0xffff) {
                out.write(0xcd);
                writeShortBE(out, (int) v);
            } else if (v <= 0xffff_ffffL) {
                out.write(0xce);
                writeIntBE(out, (int) v);
            } else {
                out.write(0xd3);
                writeLongBE(out, v);
            }
        } else if (v >= -32) {
            out.write((int) (v & 0xff));
        } else if (v >= Byte.MIN_VALUE) {
            out.write(0xd0);
            out.write((int) (v & 0xff));
        } else if (v >= Short.MIN_VALUE) {
            out.write(0xd1);
            writeShortBE(out, (int) v);
        } else if (v >= Integer.MIN_VALUE) {
            out.write(0xd2);
            writeIntBE(out, (int) v);
        } else {
            out.write(0xd3);
            writeLongBE(out, v);
        }
    }

    private static void writeString(ByteArrayOutputStream out, String text) throws IOException {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        int len = utf8.length;
        if (len <= 31) {
            out.write(0xa0 | len);
        } else if (len <= 0xff) {
            out.write(0xd9);
            out.write(len);
        } else if (len <= 0xffff) {
            out.write(0xda);
            writeShortBE(out, len);
        } else {
            out.write(0xdb);
            writeIntBE(out, len);
        }
        out.write(utf8);
    }

    private static void writeBinary(ByteArrayOutputStream out, byte[] bin) throws IOException {
        int len = bin.length;
        if (len <= 0xff) {
            out.write(0xc4);
            out.write(len);
        } else if (len <= 0xffff) {
            out.write(0xc5);
            writeShortBE(out, len);
        } else {
            out.write(0xc6);
            writeIntBE(out, len);
        }
        out.write(bin);
    }

    private static void writeArrayHeader(ByteArrayOutputStream out, int len) {
        if (len <= 15) {
            out.write(0x90 | len);
        } else if (len <= 0xffff) {
            out.write(0xdc);
            writeShortBE(out, len);
        } else {
            out.write(0xdd);
            writeIntBE(out, len);
        }
    }

    private static void writeMapHeader(ByteArrayOutputStream out, int len) {
        if (len <= 15) {
            out.write(0x80 | len);
        } else if (len <= 0xffff) {
            out.write(0xde);
            writeShortBE(out, len);
        } else {
            out.write(0xdf);
            writeIntBE(out, len);
        }
    }

    private static void writeShortBE(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static void writeIntBE(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xff);
        out.write((v >>> 16) & 0xff);
        out.write((v >>> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static void writeLongBE(ByteArrayOutputStream out, long v) {
        out.write((int) ((v >>> 56) & 0xff));
        out.write((int) ((v >>> 48) & 0xff));
        out.write((int) ((v >>> 40) & 0xff));
        out.write((int) ((v >>> 32) & 0xff));
        out.write((int) ((v >>> 24) & 0xff));
        out.write((int) ((v >>> 16) & 0xff));
        out.write((int) ((v >>> 8) & 0xff));
        out.write((int) (v & 0xff));
    }

    @RequiredArgsConstructor
    private static final class Reader {
        private final byte[] buf;
        private int pos;

        JsonNode readNode(int depth) throws IOException {
            if (depth > MAX_DEPTH) {
                throw new IOException("MessagePack nesting depth exceeds maximum of " + MAX_DEPTH);
            }
            int tag = readUint8();
            if ((tag & 0x80) == 0) {
                return IntNode.valueOf(tag);
            }
            if ((tag & 0xe0) == 0xe0) {
                return IntNode.valueOf((byte) tag);
            }
            if ((tag & 0xf0) == 0x80) {
                return readMap(tag & 0x0f, depth);
            }
            if ((tag & 0xf0) == 0x90) {
                return readArray(tag & 0x0f, depth);
            }
            if ((tag & 0xe0) == 0xa0) {
                return TextNode.valueOf(readUtf8(tag & 0x1f));
            }
            return switch (tag) {
                case 0xc0 -> NullNode.getInstance();
                case 0xc2 -> BooleanNode.FALSE;
                case 0xc3 -> BooleanNode.TRUE;
                case 0xc4 -> BinaryNode.valueOf(readBytes(readUint8()));
                case 0xc5 -> BinaryNode.valueOf(readBytes(readUint16()));
                case 0xc6 -> BinaryNode.valueOf(readBytes(readCheckedLength32()));
                case 0xc7 -> BinaryNode.valueOf(readExt(readUint8()));
                case 0xc8 -> BinaryNode.valueOf(readExt(readUint16()));
                case 0xc9 -> BinaryNode.valueOf(readExt(readCheckedLength32()));
                case 0xca -> FloatNode.valueOf(Float.intBitsToFloat(readInt32()));
                case 0xcb -> DoubleNode.valueOf(Double.longBitsToDouble(readInt64()));
                case 0xcc -> IntNode.valueOf(readUint8());
                case 0xcd -> IntNode.valueOf(readUint16());
                case 0xce -> LongNode.valueOf(Integer.toUnsignedLong(readInt32()));
                case 0xcf -> {
                    long raw = readInt64();
                    if (raw >= 0) {
                        yield LongNode.valueOf(raw);
                    }
                    yield JsonNodeFactory.instance.numberNode(new BigInteger(1, new byte[]{
                            (byte) (raw >>> 56), (byte) (raw >>> 48), (byte) (raw >>> 40), (byte) (raw >>> 32),
                            (byte) (raw >>> 24), (byte) (raw >>> 16), (byte) (raw >>> 8), (byte) raw
                    }));
                }
                case 0xd0 -> IntNode.valueOf(readInt8());
                case 0xd1 -> IntNode.valueOf(readInt16());
                case 0xd2 -> IntNode.valueOf(readInt32());
                case 0xd3 -> LongNode.valueOf(readInt64());
                case 0xd4 -> BinaryNode.valueOf(readExt(1));
                case 0xd5 -> BinaryNode.valueOf(readExt(2));
                case 0xd6 -> BinaryNode.valueOf(readExt(4));
                case 0xd7 -> BinaryNode.valueOf(readExt(8));
                case 0xd8 -> BinaryNode.valueOf(readExt(16));
                case 0xd9 -> TextNode.valueOf(readUtf8(readUint8()));
                case 0xda -> TextNode.valueOf(readUtf8(readUint16()));
                case 0xdb -> TextNode.valueOf(readUtf8(readCheckedLength32()));
                case 0xdc -> readArray(readUint16(), depth);
                case 0xdd -> readArray(readCheckedLength32(), depth);
                case 0xde -> readMap(readUint16(), depth);
                case 0xdf -> readMap(readCheckedLength32(), depth);
                default -> throw new IOException(String.format("Unsupported MessagePack format tag: 0x%02x", tag));
            };
        }

        private ArrayNode readArray(int count, int depth) throws IOException {
            if (count > remaining()) {
                throw new IOException("MessagePack array count exceeds remaining payload bytes: " + count);
            }
            ArrayNode arr = JsonNodeFactory.instance.arrayNode(count);
            for (int i = 0; i < count; i++) {
                arr.add(readNode(depth + 1));
            }
            return arr;
        }

        private ObjectNode readMap(int count, int depth) throws IOException {
            if (count > remaining() / 2) {
                throw new IOException("MessagePack map count exceeds remaining payload bytes: " + count);
            }
            ObjectNode obj = JsonNodeFactory.instance.objectNode();
            for (int i = 0; i < count; i++) {
                String key = readNode(depth + 1).asText();
                JsonNode val = readNode(depth + 1);
                obj.set(key, val);
            }
            return obj;
        }

        private byte[] readExt(int dataLen) throws IOException {
            readInt8(); // extension type byte
            return readBytes(dataLen);
        }

        private String readUtf8(int len) throws IOException {
            ensureAvailable(len);
            String s = new String(buf, pos, len, StandardCharsets.UTF_8);
            pos += len;
            return s;
        }

        private byte[] readBytes(int len) throws IOException {
            ensureAvailable(len);
            byte[] out = new byte[len];
            System.arraycopy(buf, pos, out, 0, len);
            pos += len;
            return out;
        }

        private int readCheckedLength32() throws IOException {
            long u32 = Integer.toUnsignedLong(readInt32());
            if (u32 > remaining()) {
                throw new IOException("MessagePack 32-bit length exceeds remaining payload bytes: " + u32);
            }
            return (int) u32;
        }

        private int readUint8() throws IOException {
            ensureAvailable(1);
            return buf[pos++] & 0xff;
        }

        private int readInt8() throws IOException {
            ensureAvailable(1);
            return buf[pos++];
        }

        private int readUint16() throws IOException {
            ensureAvailable(2);
            int v = ((buf[pos] & 0xff) << 8) | (buf[pos + 1] & 0xff);
            pos += 2;
            return v;
        }

        private short readInt16() throws IOException {
            return (short) readUint16();
        }

        private int readInt32() throws IOException {
            ensureAvailable(4);
            int v = ((buf[pos] & 0xff) << 24)
                    | ((buf[pos + 1] & 0xff) << 16)
                    | ((buf[pos + 2] & 0xff) << 8)
                    | (buf[pos + 3] & 0xff);
            pos += 4;
            return v;
        }

        private long readInt64() throws IOException {
            ensureAvailable(8);
            long v = ((long) (buf[pos] & 0xff) << 56)
                    | ((long) (buf[pos + 1] & 0xff) << 48)
                    | ((long) (buf[pos + 2] & 0xff) << 40)
                    | ((long) (buf[pos + 3] & 0xff) << 32)
                    | ((long) (buf[pos + 4] & 0xff) << 24)
                    | ((long) (buf[pos + 5] & 0xff) << 16)
                    | ((long) (buf[pos + 6] & 0xff) << 8)
                    | ((long) (buf[pos + 7] & 0xff));
            pos += 8;
            return v;
        }

        private int remaining() {
            return buf.length - pos;
        }

        private void ensureAvailable(int needed) throws IOException {
            if (needed < 0 || needed > remaining()) {
                throw new IOException("Unexpected end of MessagePack payload (needed " + needed + ", remaining " + remaining() + ")");
            }
        }
    }
}
