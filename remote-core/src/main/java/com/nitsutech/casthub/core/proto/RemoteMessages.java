package com.nitsutech.casthub.core.proto;

import java.io.IOException;
import java.text.Normalizer;

/**
 * Android TV Remote v2 control protocol protobuf messages (TCP 6466).
 */
public final class RemoteMessages {
    private RemoteMessages() {
    }

    // Feature bitmask flags matching RemoteConfigure.code1 / RemoteSetActive.active
    public static final int FEATURE_PING = 1;
    public static final int FEATURE_KEY = 1 << 1;
    public static final int FEATURE_IME = 1 << 2;
    public static final int FEATURE_VOICE = 1 << 3;
    public static final int FEATURE_POWER = 1 << 5;
    public static final int FEATURE_VOLUME = 1 << 6;
    public static final int FEATURE_APP_LINK = 1 << 9;

    // RemoteDirection enum
    public static final int DIRECTION_UNKNOWN = 0;
    public static final int DIRECTION_START_LONG = 1;
    public static final int DIRECTION_END_LONG = 2;
    public static final int DIRECTION_SHORT = 3;

    // Android EditorInfo IME action constants for pure-Java protocol helpers
    public static final int IME_ACTION_UNSPECIFIED = 0;
    public static final int IME_ACTION_GO = 2;
    public static final int IME_ACTION_SEARCH = 3;
    public static final int IME_ACTION_SEND = 4;
    public static final int IME_ACTION_DONE = 6;

    // Standard Android TV RemoteKeyCode values
    public static final int KEYCODE_HOME = 3;
    public static final int KEYCODE_BACK = 4;
    public static final int KEYCODE_DPAD_UP = 19;
    public static final int KEYCODE_DPAD_DOWN = 20;
    public static final int KEYCODE_DPAD_LEFT = 21;
    public static final int KEYCODE_DPAD_RIGHT = 22;
    public static final int KEYCODE_DPAD_CENTER = 23;
    public static final int KEYCODE_VOLUME_UP = 24;
    public static final int KEYCODE_VOLUME_DOWN = 25;
    public static final int KEYCODE_POWER = 26;
    public static final int KEYCODE_C = 31;
    public static final int KEYCODE_ENTER = 66;
    public static final int KEYCODE_DEL = 67;
    public static final int KEYCODE_SEARCH = 84;
    public static final int KEYCODE_MEDIA_PLAY_PAUSE = 85;
    public static final int KEYCODE_MEDIA_STOP = 86;
    public static final int KEYCODE_MEDIA_NEXT = 87;
    public static final int KEYCODE_MEDIA_PREVIOUS = 88;
    public static final int KEYCODE_MEDIA_REWIND = 89;
    public static final int KEYCODE_MEDIA_FAST_FORWARD = 90;
    public static final int KEYCODE_MEDIA_PLAY = 126;
    public static final int KEYCODE_MEDIA_PAUSE = 127;
    public static final int KEYCODE_VOLUME_MUTE = 164;
    public static final int KEYCODE_INFO = 165;
    public static final int KEYCODE_CHANNEL_UP = 166;
    public static final int KEYCODE_CHANNEL_DOWN = 167;
    public static final int KEYCODE_TV_INPUT = 170;
    public static final int KEYCODE_GUIDE = 172;
    public static final int KEYCODE_CAPTIONS = 175;
    public static final int KEYCODE_SETTINGS = 176;
    public static final int KEYCODE_MENU = 82;
    public static final int KEYCODE_SLEEP = 223;
    public static final int KEYCODE_WAKEUP = 224;

    /**
     * Maps basic lowercase ASCII characters and common punctuation to Android KeyEvent keycodes.
     * Returns 0 when the character requires IME text injection (uppercase, accents, symbols).
     */
    public static int keyCodeForChar(char c) {
        char lower = Character.toLowerCase(c);
        if (lower >= 'a' && lower <= 'z') {
            return 29 + (lower - 'a');
        }
        if (c >= '0' && c <= '9') {
            return 7 + (c - '0');
        }
        switch (c) {
            case ' ': return 62;
            case ',': return 55;
            case '.': return 56;
            case '-': return 69;
            case '=': return 70;
            case '[': return 71;
            case ']': return 72;
            case '\\': return 73;
            case ';': return 74;
            case '\'': return 75;
            case '/': return 76;
            case '@': return 77;
            case '`': return 68;
            case '+': return 81;
            case '*': return 17;
            case '#': return 18;
            default: return 0;
        }
    }

    /**
     * Maps characters to Android KeyEvent keycodes, stripping diacritics (e.g. á -> a, ñ -> n)
     * when a direct keycode does not exist.
     */
    public static int keyCodeForCharNormalized(char c) {
        int direct = keyCodeForChar(c);
        if (direct != 0) {
            return direct;
        }
        String decomposed = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFD);
        for (int i = 0; i < decomposed.length(); i++) {
            char ch = decomposed.charAt(i);
            if (ch < 0x80 && Character.getType(ch) != Character.NON_SPACING_MARK) {
                int mapped = keyCodeForChar(ch);
                if (mapped != 0) {
                    return mapped;
                }
            }
        }
        return 0;
    }

    public static final class DeviceInfo {
        public String model = "";
        public String vendor = "";
        public int unknown1;
        public String unknown2 = "";
        public String packageName = "";
        public String appVersion = "";

        public byte[] encode() {
            ProtoWriter w = new ProtoWriter();
            if (!model.isEmpty()) w.writeString(1, model);
            if (!vendor.isEmpty()) w.writeString(2, vendor);
            if (unknown1 != 0) w.writeInt32(3, unknown1);
            if (!unknown2.isEmpty()) w.writeString(4, unknown2);
            if (!packageName.isEmpty()) w.writeString(5, packageName);
            if (!appVersion.isEmpty()) w.writeString(6, appVersion);
            return w.toByteArray();
        }

        public static DeviceInfo decode(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            DeviceInfo info = new DeviceInfo();
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        info.model = r.readString();
                        break;
                    case 2:
                        info.vendor = r.readString();
                        break;
                    case 3:
                        info.unknown1 = r.readInt32();
                        break;
                    case 4:
                        info.unknown2 = r.readString();
                        break;
                    case 5:
                        info.packageName = r.readString();
                        break;
                    case 6:
                        info.appVersion = r.readString();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
            return info;
        }
    }

    public static final class RemoteConfigure {
        public int code1;
        public DeviceInfo deviceInfo;

        public byte[] encode() {
            ProtoWriter w = new ProtoWriter();
            if (code1 != 0) w.writeInt32(1, code1);
            if (deviceInfo != null) w.writeBytes(2, deviceInfo.encode());
            return w.toByteArray();
        }

        public static RemoteConfigure decode(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            RemoteConfigure cfg = new RemoteConfigure();
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        cfg.code1 = r.readInt32();
                        break;
                    case 2:
                        cfg.deviceInfo = DeviceInfo.decode(r.readBytes());
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
            return cfg;
        }
    }

    public static final class RemoteSetVolumeLevel {
        public String playerModel = "";
        public int volumeMax;
        public int volumeLevel;
        public boolean volumeMuted;

        public static RemoteSetVolumeLevel decode(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            RemoteSetVolumeLevel v = new RemoteSetVolumeLevel();
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 3:
                        v.playerModel = r.readString();
                        break;
                    case 6:
                        v.volumeMax = r.readUInt32();
                        break;
                    case 7:
                        v.volumeLevel = r.readUInt32();
                        break;
                    case 8:
                        v.volumeMuted = r.readBool();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
            return v;
        }
    }

    public static final class RemoteImeKeyInject {
        public int appCounter;
        public String appLabel = "";
        public String appPackage = "";
        public int fieldCounter;
        public String fieldValue = "";

        public static RemoteImeKeyInject decode(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            RemoteImeKeyInject inject = new RemoteImeKeyInject();
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        decodeAppInfo(r.readBytes(), inject);
                        break;
                    case 2:
                        decodeTextFieldStatus(r.readBytes(), inject);
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
            return inject;
        }

        private static void decodeAppInfo(byte[] bytes, RemoteImeKeyInject inject) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        inject.appCounter = r.readInt32();
                        break;
                    case 10:
                        inject.appLabel = r.readString();
                        break;
                    case 12:
                        inject.appPackage = r.readString();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
        }

        private static void decodeTextFieldStatus(byte[] bytes, RemoteImeKeyInject inject) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        inject.fieldCounter = r.readInt32();
                        break;
                    case 2:
                        inject.fieldValue = r.readString();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
        }
    }

    public static final class RemoteVoiceBegin {
        public int sessionId;
        public String packageName = "";

        public byte[] encode() {
            ProtoWriter w = new ProtoWriter();
            w.writeInt32(1, sessionId);
            if (packageName != null && !packageName.isEmpty()) {
                w.writeString(2, packageName);
            }
            return w.toByteArray();
        }

        public static RemoteVoiceBegin decode(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            RemoteVoiceBegin msg = new RemoteVoiceBegin();
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        msg.sessionId = r.readInt32();
                        break;
                    case 2:
                        msg.packageName = r.readString();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
            return msg;
        }
    }

    public static final class RemoteVoicePayload {
        public int sessionId;
        public byte[] samples;

        public byte[] encode() {
            ProtoWriter w = new ProtoWriter();
            w.writeInt32(1, sessionId);
            if (samples != null && samples.length > 0) {
                w.writeBytes(2, samples);
            }
            return w.toByteArray();
        }

        public static RemoteVoicePayload decode(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            RemoteVoicePayload msg = new RemoteVoicePayload();
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        msg.sessionId = r.readInt32();
                        break;
                    case 2:
                        msg.samples = r.readBytes();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
            return msg;
        }
    }

    public static final class RemoteVoiceEnd {
        public int sessionId;

        public byte[] encode() {
            ProtoWriter w = new ProtoWriter();
            w.writeInt32(1, sessionId);
            return w.toByteArray();
        }

        public static RemoteVoiceEnd decode(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            RemoteVoiceEnd msg = new RemoteVoiceEnd();
            int tag;
            while ((tag = r.readTag()) != 0) {
                if (ProtoReader.getFieldNumber(tag) == 1) {
                    msg.sessionId = r.readInt32();
                } else {
                    r.skipField(tag);
                }
            }
            return msg;
        }
    }

    public static final class RemoteMessage {
        public RemoteConfigure remoteConfigure;

        public boolean hasRemoteSetActive;
        public int remoteSetActiveValue;

        public boolean hasRemoteError;
        public boolean remoteErrorValue;

        public boolean hasPingRequest;
        public int pingVal1;
        public int pingVal2;

        public boolean hasPingResponse;
        public int pingResponseVal1;

        public boolean hasKeyInject;
        public int keyCode;
        public int keyDirection;

        public RemoteImeKeyInject imeKeyInject;

        public boolean hasImeBatchEdit;
        public int batchImeCounter;
        public int batchFieldCounter;
        public int batchStart = -1;
        public int batchEnd = -1;
        public int batchAction = -1;
        public String batchText;

        public boolean hasImeShowRequest;
        public int showRequestFieldCounter;
        public boolean hasShowRequestFieldValue;
        public String showRequestFieldValue = "";

        public boolean hasRemoteStart;
        public boolean remoteStartStarted;

        public RemoteSetVolumeLevel volumeLevel;

        public boolean hasAppLinkLaunch;
        public String appLink;

        public RemoteVoiceBegin remoteVoiceBegin;
        public RemoteVoicePayload remoteVoicePayload;
        public RemoteVoiceEnd remoteVoiceEnd;

        public static RemoteMessage configure(int code1, DeviceInfo deviceInfo) {
            RemoteMessage m = new RemoteMessage();
            m.remoteConfigure = new RemoteConfigure();
            m.remoteConfigure.code1 = code1;
            m.remoteConfigure.deviceInfo = deviceInfo;
            return m;
        }

        public static RemoteMessage setActive(int activeFeatures) {
            RemoteMessage m = new RemoteMessage();
            m.hasRemoteSetActive = true;
            m.remoteSetActiveValue = activeFeatures;
            return m;
        }

        public static RemoteMessage pingResponse(int val1) {
            RemoteMessage m = new RemoteMessage();
            m.hasPingResponse = true;
            m.pingResponseVal1 = val1;
            return m;
        }

        public static RemoteMessage keyInject(int keyCode, int direction) {
            RemoteMessage m = new RemoteMessage();
            m.hasKeyInject = true;
            m.keyCode = keyCode;
            m.keyDirection = direction;
            return m;
        }

        public static RemoteMessage imeBatchEditText(int imeCounter, int fieldCounter, String text) {
            RemoteMessage m = new RemoteMessage();
            m.hasImeBatchEdit = true;
            m.batchImeCounter = imeCounter;
            m.batchFieldCounter = fieldCounter;
            m.batchText = text;
            return m;
        }

        public static RemoteMessage imeBatchEditReplace(
                int imeCounter, int fieldCounter, int start, int end, String text) {
            RemoteMessage m = new RemoteMessage();
            m.hasImeBatchEdit = true;
            m.batchImeCounter = imeCounter;
            m.batchFieldCounter = fieldCounter;
            m.batchStart = start;
            m.batchEnd = end;
            m.batchText = text;
            return m;
        }

        public static RemoteMessage imeBatchEditAction(int imeCounter, int fieldCounter, int action) {
            RemoteMessage m = new RemoteMessage();
            m.hasImeBatchEdit = true;
            m.batchImeCounter = imeCounter;
            m.batchFieldCounter = fieldCounter;
            m.batchAction = action;
            return m;
        }

        public static RemoteMessage launchAppLink(String appLink) {
            RemoteMessage m = new RemoteMessage();
            m.hasAppLinkLaunch = true;
            m.appLink = appLink;
            return m;
        }

        public static RemoteMessage voiceBegin(int sessionId) {
            RemoteMessage m = new RemoteMessage();
            m.remoteVoiceBegin = new RemoteVoiceBegin();
            m.remoteVoiceBegin.sessionId = sessionId;
            return m;
        }

        public static RemoteMessage voicePayload(int sessionId, byte[] samples) {
            RemoteMessage m = new RemoteMessage();
            m.remoteVoicePayload = new RemoteVoicePayload();
            m.remoteVoicePayload.sessionId = sessionId;
            m.remoteVoicePayload.samples = samples;
            return m;
        }

        public static RemoteMessage voiceEnd(int sessionId) {
            RemoteMessage m = new RemoteMessage();
            m.remoteVoiceEnd = new RemoteVoiceEnd();
            m.remoteVoiceEnd.sessionId = sessionId;
            return m;
        }

        public byte[] encode() {
            ProtoWriter w = new ProtoWriter();
            if (remoteConfigure != null) {
                w.writeBytes(1, remoteConfigure.encode());
            }
            if (hasRemoteSetActive) {
                ProtoWriter active = new ProtoWriter();
                if (remoteSetActiveValue != 0) active.writeInt32(1, remoteSetActiveValue);
                w.writeMessage(2, active);
            }
            if (hasPingRequest) {
                ProtoWriter ping = new ProtoWriter();
                if (pingVal1 != 0) ping.writeInt32(1, pingVal1);
                if (pingVal2 != 0) ping.writeInt32(2, pingVal2);
                w.writeMessage(8, ping);
            }
            if (hasPingResponse) {
                ProtoWriter pong = new ProtoWriter();
                if (pingResponseVal1 != 0) pong.writeInt32(1, pingResponseVal1);
                w.writeMessage(9, pong);
            }
            if (hasKeyInject) {
                ProtoWriter ki = new ProtoWriter();
                if (keyCode != 0) ki.writeEnum(1, keyCode);
                if (keyDirection != 0) ki.writeEnum(2, keyDirection);
                w.writeMessage(10, ki);
            }
            if (hasImeBatchEdit) {
                ProtoWriter editInfo = new ProtoWriter();
                if (batchAction >= 0) {
                    ProtoWriter action = new ProtoWriter();
                    action.writeInt32(1, batchAction);
                    editInfo.writeInt32(1, 5);
                    editInfo.writeMessage(2, action);
                } else {
                    ProtoWriter imeObj = new ProtoWriter();
                    String val = batchText != null ? batchText : "";
                    int startIdx = batchStart >= 0 ? batchStart : val.length();
                    int endIdx = batchEnd >= 0 ? batchEnd : val.length();
                    imeObj.writeInt32(1, startIdx);
                    imeObj.writeInt32(2, endIdx);
                    imeObj.writeString(3, val);
                    editInfo.writeInt32(1, 1);
                    editInfo.writeMessage(2, imeObj);
                }

                ProtoWriter batch = new ProtoWriter();
                if (batchImeCounter != 0) batch.writeInt32(1, batchImeCounter);
                if (batchFieldCounter != 0) batch.writeInt32(2, batchFieldCounter);
                batch.writeMessage(3, editInfo);
                w.writeMessage(21, batch);
            }
            if (hasRemoteStart) {
                ProtoWriter start = new ProtoWriter();
                if (remoteStartStarted) start.writeBool(1, true);
                w.writeMessage(40, start);
            }
            if (hasAppLinkLaunch) {
                ProtoWriter launch = new ProtoWriter();
                if (appLink != null && !appLink.isEmpty()) {
                    launch.writeString(1, appLink);
                }
                w.writeMessage(90, launch);
            }
            if (remoteVoiceBegin != null) {
                w.writeBytes(30, remoteVoiceBegin.encode());
            }
            if (remoteVoicePayload != null) {
                w.writeBytes(31, remoteVoicePayload.encode());
            }
            if (remoteVoiceEnd != null) {
                w.writeBytes(32, remoteVoiceEnd.encode());
            }
            return w.toByteArray();
        }

        public static RemoteMessage decode(byte[] bytes) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            RemoteMessage m = new RemoteMessage();
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        m.remoteConfigure = RemoteConfigure.decode(r.readBytes());
                        break;
                    case 2:
                        m.hasRemoteSetActive = true;
                        m.remoteSetActiveValue = decodeSingleInt32Field(r.readBytes(), 1);
                        break;
                    case 3:
                        m.hasRemoteError = true;
                        decodeRemoteError(r.readBytes(), m);
                        break;
                    case 8:
                        m.hasPingRequest = true;
                        decodePingRequest(r.readBytes(), m);
                        break;
                    case 9:
                        m.hasPingResponse = true;
                        m.pingResponseVal1 = decodeSingleInt32Field(r.readBytes(), 1);
                        break;
                    case 10:
                        m.hasKeyInject = true;
                        decodeKeyInject(r.readBytes(), m);
                        break;
                    case 20:
                        m.imeKeyInject = RemoteImeKeyInject.decode(r.readBytes());
                        break;
                    case 21:
                        m.hasImeBatchEdit = true;
                        decodeBatchEditCounters(r.readBytes(), m);
                        break;
                    case 22:
                        m.hasImeShowRequest = true;
                        decodeShowRequest(r.readBytes(), m);
                        break;
                    case 30:
                        m.remoteVoiceBegin = RemoteVoiceBegin.decode(r.readBytes());
                        break;
                    case 31:
                        m.remoteVoicePayload = RemoteVoicePayload.decode(r.readBytes());
                        break;
                    case 32:
                        m.remoteVoiceEnd = RemoteVoiceEnd.decode(r.readBytes());
                        break;
                    case 40:
                        m.hasRemoteStart = true;
                        m.remoteStartStarted = decodeSingleBoolField(r.readBytes(), 1);
                        break;
                    case 50:
                        m.volumeLevel = RemoteSetVolumeLevel.decode(r.readBytes());
                        break;
                    case 90:
                        m.hasAppLinkLaunch = true;
                        m.appLink = decodeSingleStringField(r.readBytes(), 1);
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
            return m;
        }

        private static int decodeSingleInt32Field(byte[] bytes, int targetField) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int val = 0;
            int tag;
            while ((tag = r.readTag()) != 0) {
                if (ProtoReader.getFieldNumber(tag) == targetField) {
                    val = r.readInt32();
                } else {
                    r.skipField(tag);
                }
            }
            return val;
        }

        private static boolean decodeSingleBoolField(byte[] bytes, int targetField) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            boolean val = false;
            int tag;
            while ((tag = r.readTag()) != 0) {
                if (ProtoReader.getFieldNumber(tag) == targetField) {
                    val = r.readBool();
                } else {
                    r.skipField(tag);
                }
            }
            return val;
        }

        private static String decodeSingleStringField(byte[] bytes, int targetField) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            String val = "";
            int tag;
            while ((tag = r.readTag()) != 0) {
                if (ProtoReader.getFieldNumber(tag) == targetField) {
                    val = r.readString();
                } else {
                    r.skipField(tag);
                }
            }
            return val;
        }

        private static void decodeRemoteError(byte[] bytes, RemoteMessage m) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int tag;
            while ((tag = r.readTag()) != 0) {
                if (ProtoReader.getFieldNumber(tag) == 1) {
                    m.remoteErrorValue = r.readBool();
                } else {
                    r.skipField(tag);
                }
            }
        }

        private static void decodePingRequest(byte[] bytes, RemoteMessage m) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        m.pingVal1 = r.readInt32();
                        break;
                    case 2:
                        m.pingVal2 = r.readInt32();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
        }

        private static void decodeKeyInject(byte[] bytes, RemoteMessage m) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        m.keyCode = r.readInt32();
                        break;
                    case 2:
                        m.keyDirection = r.readInt32();
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
        }

        private static void decodeBatchEditCounters(byte[] bytes, RemoteMessage m) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int tag;
            while ((tag = r.readTag()) != 0) {
                switch (ProtoReader.getFieldNumber(tag)) {
                    case 1:
                        m.batchImeCounter = r.readInt32();
                        break;
                    case 2:
                        m.batchFieldCounter = r.readInt32();
                        break;
                    case 3:
                        decodeEditInfo(r.readBytes(), m);
                        break;
                    default:
                        r.skipField(tag);
                        break;
                }
            }
        }

        private static void decodeEditInfo(byte[] bytes, RemoteMessage m) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int tag;
            while ((tag = r.readTag()) != 0) {
                if (ProtoReader.getFieldNumber(tag) == 2) {
                    ProtoReader obj = new ProtoReader(r.readBytes());
                    int oTag;
                    while ((oTag = obj.readTag()) != 0) {
                        if (ProtoReader.getFieldNumber(oTag) == 3) {
                            m.batchText = obj.readString();
                        } else {
                            obj.skipField(oTag);
                        }
                    }
                } else {
                    r.skipField(tag);
                }
            }
        }

        private static void decodeShowRequest(byte[] bytes, RemoteMessage m) throws IOException {
            ProtoReader r = new ProtoReader(bytes);
            int tag;
            while ((tag = r.readTag()) != 0) {
                if (ProtoReader.getFieldNumber(tag) == 2) {
                    ProtoReader statusReader = new ProtoReader(r.readBytes());
                    int sTag;
                    while ((sTag = statusReader.readTag()) != 0) {
                        switch (ProtoReader.getFieldNumber(sTag)) {
                            case 1:
                                m.showRequestFieldCounter = statusReader.readInt32();
                                break;
                            case 2:
                                m.hasShowRequestFieldValue = true;
                                m.showRequestFieldValue = statusReader.readString();
                                break;
                            default:
                                statusReader.skipField(sTag);
                                break;
                        }
                    }
                } else {
                    r.skipField(tag);
                }
            }
        }
    }
}
