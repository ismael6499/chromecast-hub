package com.nitsutech.casthub.core.proto;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Minimal Protobuf wire-format encoder supporting varints, strings, bytes, and length-delimited framing.
 */
public final class ProtoWriter {
    public static final int WIRE_VARINT = 0;
    public static final int WIRE_FIXED64 = 1;
    public static final int WIRE_LENGTH_DELIMITED = 2;
    public static final int WIRE_FIXED32 = 5;

    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

    public void writeTag(int fieldNumber, int wireType) {
        writeRawVarint32((fieldNumber << 3) | wireType);
    }

    public void writeUInt32(int fieldNumber, int value) {
        writeTag(fieldNumber, WIRE_VARINT);
        writeRawVarint32(value);
    }

    public void writeInt32(int fieldNumber, int value) {
        writeTag(fieldNumber, WIRE_VARINT);
        if (value >= 0) {
            writeRawVarint32(value);
        } else {
            writeRawVarint64(value);
        }
    }

    public void writeBool(int fieldNumber, boolean value) {
        writeTag(fieldNumber, WIRE_VARINT);
        buffer.write(value ? 1 : 0);
    }

    public void writeEnum(int fieldNumber, int value) {
        writeInt32(fieldNumber, value);
    }

    public void writeString(int fieldNumber, String value) {
        if (value == null) {
            return;
        }
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        writeBytes(fieldNumber, utf8);
    }

    public void writeBytes(int fieldNumber, byte[] value) {
        if (value == null) {
            return;
        }
        writeTag(fieldNumber, WIRE_LENGTH_DELIMITED);
        writeRawVarint32(value.length);
        buffer.write(value, 0, value.length);
    }

    public void writeMessage(int fieldNumber, ProtoWriter subMessage) {
        if (subMessage == null) {
            return;
        }
        writeBytes(fieldNumber, subMessage.toByteArray());
    }

    public void writeRawVarint32(int value) {
        int v = value;
        while ((v & ~0x7F) != 0) {
            buffer.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        buffer.write(v);
    }

    public void writeRawVarint64(long value) {
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            buffer.write(((int) v & 0x7F) | 0x80);
            v >>>= 7;
        }
        buffer.write((int) v);
    }

    public byte[] toByteArray() {
        return buffer.toByteArray();
    }

    public static void writeVarintToStream(OutputStream out, int value) throws IOException {
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    public static void writeFramedMessage(OutputStream out, byte[] payload) throws IOException {
        writeVarintToStream(out, payload.length);
        out.write(payload);
        out.flush();
    }
}
