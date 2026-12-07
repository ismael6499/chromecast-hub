package com.nitsutech.casthub.core.proto;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Minimal Protobuf wire-format decoder and varint-length frame reader.
 */
public final class ProtoReader {
    private static final int MAX_FRAME_BYTES = 1024 * 1024;

    private final byte[] data;
    private final int limit;
    private int pos;

    public ProtoReader(byte[] data) {
        this(data, 0, data.length);
    }

    public ProtoReader(byte[] data, int offset, int length) {
        this.data = data;
        this.pos = offset;
        this.limit = offset + length;
    }

    public boolean hasRemaining() {
        return pos < limit;
    }

    /**
     * Reads next tag and returns it, or 0 if end of buffer is reached.
     */
    public int readTag() throws IOException {
        if (!hasRemaining()) {
            return 0;
        }
        int tag = (int) readRawVarint64();
        if ((tag >>> 3) == 0) {
            throw new IOException("Invalid protobuf field number 0");
        }
        return tag;
    }

    public static int getFieldNumber(int tag) {
        return tag >>> 3;
    }

    public static int getWireType(int tag) {
        return tag & 0x07;
    }

    public long readRawVarint64() throws IOException {
        long result = 0;
        int shift = 0;
        while (shift < 64) {
            if (pos >= limit) {
                throw new EOFException("Truncated varint in protobuf payload");
            }
            byte b = data[pos++];
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
        }
        throw new IOException("Malformed varint exceeds 64 bits");
    }

    public int readInt32() throws IOException {
        return (int) readRawVarint64();
    }

    public int readUInt32() throws IOException {
        return (int) readRawVarint64();
    }

    public boolean readBool() throws IOException {
        return readRawVarint64() != 0L;
    }

    public byte[] readBytes() throws IOException {
        int len = readUInt32();
        if (len < 0 || len > limit - pos) {
            throw new IOException("Invalid length-delimited size: " + len);
        }
        byte[] out = new byte[len];
        System.arraycopy(data, pos, out, 0, len);
        pos += len;
        return out;
    }

    public String readString() throws IOException {
        return new String(readBytes(), StandardCharsets.UTF_8);
    }

    public void skipField(int tag) throws IOException {
        int wireType = getWireType(tag);
        switch (wireType) {
            case ProtoWriter.WIRE_VARINT:
                readRawVarint64();
                break;
            case ProtoWriter.WIRE_FIXED64:
                skipBytes(8);
                break;
            case ProtoWriter.WIRE_LENGTH_DELIMITED:
                int len = readUInt32();
                skipBytes(len);
                break;
            case ProtoWriter.WIRE_FIXED32:
                skipBytes(4);
                break;
            default:
                throw new IOException("Unsupported wire type: " + wireType);
        }
    }

    private void skipBytes(int count) throws IOException {
        if (count < 0 || count > limit - pos) {
            throw new IOException("Invalid skip count: " + count);
        }
        pos += count;
    }

    /**
     * Reads one varint-delimited message frame from stream; returns null on clean EOF before frame start.
     */
    public static byte[] readFramedMessage(InputStream in) throws IOException {
        int first = in.read();
        if (first < 0) {
            return null;
        }
        int length = first & 0x7F;
        int shift = 7;
        int b = first;
        while ((b & 0x80) != 0) {
            if (shift >= 32) {
                throw new IOException("Malformed frame length varint");
            }
            b = in.read();
            if (b < 0) {
                throw new EOFException("EOF while reading frame length varint");
            }
            length |= (b & 0x7F) << shift;
            shift += 7;
        }
        if (length < 0 || length > MAX_FRAME_BYTES) {
            throw new IOException("Frame length out of bounds: " + length);
        }
        byte[] payload = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(payload, offset, length - offset);
            if (read < 0) {
                throw new EOFException("EOF while reading frame payload (" + offset + "/" + length + ")");
            }
            offset += read;
        }
        return payload;
    }
}
