package com.nitsutech.casthub.core.proto;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Android TV Remote v2 Polo pairing protobuf messages (TCP 6467).
 */
public final class PoloMessages {
    private PoloMessages() {
    }

    public static final int STATUS_OK = 200;
    public static final int STATUS_ERROR = 400;
    public static final int STATUS_BAD_CONFIGURATION = 401;
    public static final int STATUS_BAD_SECRET = 402;

    public static final int ENCODING_TYPE_UNKNOWN = 0;
    public static final int ENCODING_TYPE_ALPHANUMERIC = 1;
    public static final int ENCODING_TYPE_NUMERIC = 2;
    public static final int ENCODING_TYPE_HEXADECIMAL = 3;
    public static final int ENCODING_TYPE_QRCODE = 4;

    public static final int ROLE_TYPE_UNKNOWN = 0;
    public static final int ROLE_TYPE_INPUT = 1;
    public static final int ROLE_TYPE_OUTPUT = 2;

    public static final class Encoding {
        public final int type;
        public final int symbolLength;

        public Encoding(int type, int symbolLength) {
            this.type = type;
            this.symbolLength = symbolLength;
        }

        public byte[] encode() {
            ProtoWriter w = new ProtoWriter();
            w.writeEnum(1, type);
            w.writeUInt32(2, symbolLength);
            return w.toByteArray();
        }

        public static Encoding decode(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int type = ENCODING_TYPE_UNKNOWN;
            int symbolLength = 0;
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        type = r.readInt32();
                        break;
                    case 2:
                        symbolLength = r.readUInt32();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
            return new Encoding(type, symbolLength);
        }
    }

    public static final class Options {
        public final List<Encoding> inputEncodings = new ArrayList<>();
        public final List<Encoding> outputEncodings = new ArrayList<>();
        public int preferredRole = ROLE_TYPE_UNKNOWN;

        public byte[] encode() {
            ProtoWriter w = new ProtoWriter();
            for (Encoding enc : inputEncodings) {
                w.writeBytes(1, enc.encode());
            }
            for (Encoding enc : outputEncodings) {
                w.writeBytes(2, enc.encode());
            }
            if (preferredRole != ROLE_TYPE_UNKNOWN) {
                w.writeEnum(3, preferredRole);
            }
            return w.toByteArray();
        }

        public static Options decode(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            Options opts = new Options();
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        opts.inputEncodings.add(Encoding.decode(r.readBytes()));
                        break;
                    case 2:
                        opts.outputEncodings.add(Encoding.decode(r.readBytes()));
                        break;
                    case 3:
                        opts.preferredRole = r.readInt32();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
            return opts;
        }
    }

    public static final class OuterMessage {
        public int protocolVersion = 2;
        public int status = STATUS_OK;

        public String pairingRequestServiceName;
        public String pairingRequestClientName;
        public boolean hasPairingRequest;

        public String pairingRequestAckServerName;
        public boolean hasPairingRequestAck;

        public Options options;
        public Encoding configurationEncoding;
        public int configurationClientRole = ROLE_TYPE_UNKNOWN;
        public boolean hasConfiguration;

        public boolean hasConfigurationAck;

        public byte[] secret;
        public boolean hasSecret;

        public byte[] secretAck;
        public boolean hasSecretAck;

        public static OuterMessage pairingRequest(String serviceName, String clientName) {
            OuterMessage m = new OuterMessage();
            m.hasPairingRequest = true;
            m.pairingRequestServiceName = serviceName;
            m.pairingRequestClientName = clientName;
            return m;
        }

        public static OuterMessage inputHexOptions(int symbolLength) {
            OuterMessage m = new OuterMessage();
            Options opts = new Options();
            opts.preferredRole = ROLE_TYPE_INPUT;
            opts.inputEncodings.add(new Encoding(ENCODING_TYPE_HEXADECIMAL, symbolLength));
            m.options = opts;
            return m;
        }

        public static OuterMessage inputHexConfiguration(int symbolLength) {
            OuterMessage m = new ProtoWriterDummy().outer;
            m.hasConfiguration = true;
            m.configurationEncoding = new Encoding(ENCODING_TYPE_HEXADECIMAL, symbolLength);
            m.configurationClientRole = ROLE_TYPE_INPUT;
            return m;
        }

        public static OuterMessage secret(byte[] secretHash) {
            OuterMessage m = new OuterMessage();
            m.hasSecret = true;
            m.secret = secretHash;
            return m;
        }

        private static final class ProtoWriterDummy {
            final OuterMessage outer = new OuterMessage();
        }

        public byte[] encode() {
            ProtoWriter w = new ProtoWriter();
            w.writeUInt32(1, protocolVersion);
            w.writeEnum(2, status);

            if (hasPairingRequest) {
                ProtoWriter req = new ProtoWriter();
                req.writeString(1, pairingRequestServiceName != null ? pairingRequestServiceName : "");
                if (pairingRequestClientName != null) {
                    req.writeString(2, pairingRequestClientName);
                }
                w.writeMessage(10, req);
            }
            if (hasPairingRequestAck) {
                ProtoWriter ack = new ProtoWriter();
                if (pairingRequestAckServerName != null) {
                    ack.writeString(1, pairingRequestAckServerName);
                }
                w.writeMessage(11, ack);
            }
            if (options != null) {
                w.writeBytes(20, options.encode());
            }
            if (hasConfiguration) {
                ProtoWriter cfg = new ProtoWriter();
                if (configurationEncoding != null) {
                    cfg.writeBytes(1, configurationEncoding.encode());
                }
                cfg.writeEnum(2, configurationClientRole);
                w.writeMessage(30, cfg);
            }
            if (hasConfigurationAck) {
                w.writeBytes(31, new byte[0]);
            }
            if (hasSecret) {
                ProtoWriter sec = new ProtoWriter();
                sec.writeBytes(1, secret != null ? secret : new byte[0]);
                w.writeMessage(40, sec);
            }
            if (hasSecretAck) {
                ProtoWriter ack = new ProtoWriter();
                ack.writeBytes(1, secretAck != null ? secretAck : new byte[0]);
                w.writeMessage(41, ack);
            }
            return w.toByteArray();
        }

        public static OuterMessage decode(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            OuterMessage m = new OuterMessage();
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        m.protocolVersion = r.readUInt32();
                        break;
                    case 2:
                        m.status = r.readInt32();
                        break;
                    case 10:
                        m.hasPairingRequest = true;
                        decodePairingRequest(r.readBytes(), m);
                        break;
                    case 11:
                        m.hasPairingRequestAck = true;
                        m.pairingRequestAckServerName = decodePairingRequestAck(r.readBytes());
                        break;
                    case 20:
                        m.options = Options.decode(r.readBytes());
                        break;
                    case 30:
                        m.hasConfiguration = true;
                        decodeConfiguration(r.readBytes(), m);
                        break;
                    case 31:
                        r.readBytes();
                        m.hasConfigurationAck = true;
                        break;
                    case 40:
                        m.hasSecret = true;
                        m.secret = decodeSingleBytesField(r.readBytes());
                        break;
                    case 41:
                        m.hasSecretAck = true;
                        m.secretAck = decodeSingleBytesField(r.readBytes());
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
            return m;
        }

        private static void decodePairingRequest(byte[] bytes, OuterMessage m) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        m.pairingRequestServiceName = r.readString();
                        break;
                    case 2:
                        m.pairingRequestClientName = r.readString();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
        }

        private static String decodePairingRequestAck(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            String serverName = null;
            int tag;
            while ((tag = r.readTag()) != 0) {
                if (ProtoReader.getFieldNumber(tag) == 1) {
                    serverName = r.readString();
                } else {
                    r.skipField(tag);
                }
            }
            return serverName;
        }

        private static void decodeConfiguration(byte[] bytes, OuterMessage m) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        m.configurationEncoding = Encoding.decode(r.readBytes());
                        break;
                    case 2:
                        m.configurationClientRole = r.readInt32();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
        }

        private static byte[] decodeSingleBytesField(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            byte[] out = new byte[0];
            int tag;
            while ((tag = r.readTag()) != 0) {
                if (ProtoReader.getFieldNumber(tag) == 1) {
                    out = r.readBytes();
                } else {
                    r.skipField(tag);
                }
            }
            return out;
        }
    }
}
