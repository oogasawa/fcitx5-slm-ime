package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The minimal protobuf encoder/decoder of eval_mozc.py. A decoded field value is a {@code Long} (varint) or a
 * {@code byte[]} (length-delimited data, or the content of a group).
 *
 * <p>{@link MozcClient} builds its commands and reads its responses with it. All methods are static and keep no
 * state, so any thread may call them.
 */
final class Pb {
    /** Not instantiable: static helpers only. */
    private Pb() {}

    /**
     * Encodes a length-delimited field.
     *
     * @param fieldNumber the number of the field
     * @param data        the content
     * @return the tag, the length and the content
     */
    static byte[] bytes(int fieldNumber, byte[] data) {
        return field(fieldNumber, 2, cat(varintEncode(data.length), data));
    }

    /**
     * Joins byte arrays.
     *
     * @param parts the arrays
     * @return a new array with all the bytes in order
     */
    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return out.toByteArray();
    }

    /**
     * Port of {@code _decode_fields}: reads the fields of a message. Fields of the 32-bit and 64-bit wire types are
     * skipped; a group is kept as the bytes between its start and end tags.
     *
     * @param data the encoded message
     * @return the values of each field number in the order of the data; the field numbers are in order of first
     *         appearance
     * @throws IllegalArgumentException if a field has a wire type that is not supported, with the text of Python's
     *                                  {@code ValueError}
     * @throws ArrayIndexOutOfBoundsException if a varint is cut off by the end of the data, as Python's
     *                                        {@code IndexError} is
     */
    static Map<Integer, List<Object>> decodeFields(byte[] data) {
        Map<Integer, List<Object>> fields = new LinkedHashMap<>();
        int pos = 0;
        while (pos < data.length) {
            Varint t = varintDecode(data, pos);
            pos = t.pos();
            long tag = t.value();
            int fieldNumber = (int) (tag >>> 3);
            int wireType = (int) (tag & 0x07);
            if (wireType == 0) {
                Varint v = varintDecode(data, pos);
                pos = v.pos();
                fields.computeIfAbsent(fieldNumber, k -> new ArrayList<>()).add(v.value());
            } else if (wireType == 2) {
                Varint l = varintDecode(data, pos);
                pos = l.pos();
                long length = l.value();
                fields.computeIfAbsent(fieldNumber, k -> new ArrayList<>()).add(slice(data, pos, pos + length));
                pos += (int) length;
            } else if (wireType == 3) {
                int start = pos;
                int depth = 1;
                while (depth > 0 && pos < data.length) {
                    Varint it = varintDecode(data, pos);
                    pos = it.pos();
                    int innerWire = (int) (it.value() & 0x07);
                    if (innerWire == 3) {
                        depth++;
                    } else if (innerWire == 4) {
                        depth--;
                        if (depth == 0) {
                            break;
                        }
                    } else if (innerWire == 0) {
                        pos = varintDecode(data, pos).pos();
                    } else if (innerWire == 2) {
                        Varint il = varintDecode(data, pos);
                        pos = il.pos();
                        pos += (int) il.value();
                    } else if (innerWire == 5) {
                        pos += 4;
                    } else if (innerWire == 1) {
                        pos += 8;
                    }
                }
                int end = pos - varintEncode(((long) fieldNumber << 3) | 4).length;
                fields.computeIfAbsent(fieldNumber, k -> new ArrayList<>()).add(slice(data, start, end));
            } else if (wireType == 4) {
                break;
            } else if (wireType == 5) {
                pos += 4;
            } else if (wireType == 1) {
                pos += 8;
            } else {
                throw new IllegalArgumentException("ValueError: Unsupported wire type " + wireType + " at pos " + pos);
            }
        }
        return fields;
    }

    /**
     * Encodes a field: its tag (number and wire type) followed by the payload.
     *
     * @param fieldNumber the number of the field
     * @param wireType    the wire type, 0 to 5
     * @param payload     the bytes after the tag
     * @return the tag and the payload
     */
    static byte[] field(int fieldNumber, int wireType, byte[] payload) {
        return cat(varintEncode(((long) fieldNumber << 3) | wireType), payload);
    }

    /**
     * Returns the first value of a field, as {@code fields.get(n, [None])[0]} does.
     *
     * @param fields the decoded fields
     * @param n      the field number
     * @return the first value, or null if the field is absent
     */
    static Object first(Map<Integer, List<Object>> fields, int n) {
        List<Object> l = fields.get(n);
        return l == null ? null : l.get(0);
    }

    /**
     * Cuts a part of an array as Python's {@code data[a:b]} does: indexes are clamped to the array, and the slice is
     * empty when {@code b} is before {@code a}.
     *
     * @param data the array
     * @param a    the start index
     * @param b    the end index, not included
     * @return a new array with the part
     */
    private static byte[] slice(byte[] data, long a, long b) {
        int from = (int) Math.max(0, Math.min(a, data.length));
        int to = (int) Math.max(0, Math.min(b, data.length));
        if (to < from) {
            return new byte[0];
        }
        return java.util.Arrays.copyOfRange(data, from, to);
    }

    /**
     * Encodes an embedded message as a length-delimited field.
     *
     * @param fieldNumber the number of the field
     * @param msg         the encoded message
     * @return the tag, the length and the message
     */
    static byte[] submsg(int fieldNumber, byte[] msg) {
        return bytes(fieldNumber, msg);
    }

    /**
     * Encodes a varint field.
     *
     * @param fieldNumber the number of the field
     * @param value       the value
     * @return the tag and the varint
     */
    static byte[] varint(int fieldNumber, long value) {
        return field(fieldNumber, 0, varintEncode(value));
    }

    /**
     * Decodes the varint that starts at {@code pos}.
     *
     * @param data the bytes
     * @param pos  the index of the first byte of the varint
     * @return the value and the index after the varint
     * @throws ArrayIndexOutOfBoundsException if the data ends inside the varint
     */
    static Varint varintDecode(byte[] data, int pos) {
        long result = 0;
        int shift = 0;
        while (true) {
            int b = data[pos] & 0xFF; // throws at the end of the data, like Python's IndexError
            pos++;
            result |= (long) (b & 0x7F) << shift;
            shift += 7;
            if ((b & 0x80) == 0) {
                break;
            }
        }
        return new Varint(result, pos);
    }

    /**
     * Encodes a non-negative or unsigned 64-bit value as a protobuf varint.
     *
     * @param v the value, read as unsigned
     * @return the bytes, 7 bits of the value in each, lowest first
     */
    static byte[] varintEncode(long v) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            int bits = (int) (v & 0x7F);
            v >>>= 7;
            if (v != 0) {
                out.write(bits | 0x80);
            } else {
                out.write(bits);
                break;
            }
        }
        return out.toByteArray();
    }

    /**
     * Result of a varint read: the value and the position after it.
     *
     * @param value the value
     * @param pos   the index after the varint
     */
    record Varint(long value, int pos) {}
}
