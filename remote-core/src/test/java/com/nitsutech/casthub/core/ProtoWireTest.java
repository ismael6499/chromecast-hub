package com.nitsutech.casthub.core;

import com.google.protobuf.CodedOutputStream;
import com.nitsutech.casthub.companion.YoutubeQueueClient;
import com.nitsutech.casthub.core.proto.PoloMessages;
import com.nitsutech.casthub.core.proto.ProtoReader;
import com.nitsutech.casthub.core.proto.ProtoWriter;
import com.nitsutech.casthub.core.proto.RemoteMessages;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ProtoWireTest {
    @Test
    public void poloOuterMessageMatchesGoogleCodedOutputStreamBytes() throws Exception {
        PoloMessages.OuterMessage req = PoloMessages.OuterMessage.pairingRequest("atvremote", "CastHub");
        byte[] encoded = req.encode();

        ByteArrayOutputStream inner = new ByteArrayOutputStream();
        CodedOutputStream cInner = CodedOutputStream.newInstance(inner);
        cInner.writeString(1, "atvremote");
        cInner.writeString(2, "CastHub");
        cInner.flush();

        ByteArrayOutputStream outer = new ByteArrayOutputStream();
        CodedOutputStream cOuter = CodedOutputStream.newInstance(outer);
        cOuter.writeUInt32(1, 2);
        cOuter.writeEnum(2, 200);
        cOuter.writeByteArray(10, inner.toByteArray());
        cOuter.flush();

        assertArrayEquals(outer.toByteArray(), encoded);

        PoloMessages.OuterMessage decoded = PoloMessages.OuterMessage.decode(encoded);
        assertEquals(2, decoded.protocolVersion);
        assertEquals(PoloMessages.STATUS_OK, decoded.status);
        assertTrue(decoded.hasPairingRequest);
        assertEquals("atvremote", decoded.pairingRequestServiceName);
        assertEquals("CastHub", decoded.pairingRequestClientName);
    }

    @Test
    public void remoteMessageRoundTripCoversKeyImeVolumePowerAndAppLink() throws Exception {
        RemoteMessages.RemoteMessage keyMsg = RemoteMessages.RemoteMessage.keyInject(
                RemoteMessages.KEYCODE_DPAD_RIGHT, RemoteMessages.DIRECTION_START_LONG);
        RemoteMessages.RemoteMessage decodedKey = RemoteMessages.RemoteMessage.decode(keyMsg.encode());
        assertTrue(decodedKey.hasKeyInject);
        assertEquals(RemoteMessages.KEYCODE_DPAD_RIGHT, decodedKey.keyCode);
        assertEquals(RemoteMessages.DIRECTION_START_LONG, decodedKey.keyDirection);

        RemoteMessages.RemoteMessage launchMsg = RemoteMessages.RemoteMessage.launchAppLink("vnd.youtube://");
        RemoteMessages.RemoteMessage decodedLaunch = RemoteMessages.RemoteMessage.decode(launchMsg.encode());
        assertTrue(decodedLaunch.hasAppLinkLaunch);
        assertEquals("vnd.youtube://", decodedLaunch.appLink);

        RemoteMessages.RemoteMessage imeMsg = RemoteMessages.RemoteMessage.imeBatchEditText(3, 7, "lofi");
        byte[] imeBytes = imeMsg.encode();

        ByteArrayOutputStream objOut = new ByteArrayOutputStream();
        CodedOutputStream cObj = CodedOutputStream.newInstance(objOut);
        cObj.writeInt32(1, 4);
        cObj.writeInt32(2, 4);
        cObj.writeString(3, "lofi");
        cObj.flush();

        ByteArrayOutputStream editOut = new ByteArrayOutputStream();
        CodedOutputStream cEdit = CodedOutputStream.newInstance(editOut);
        cEdit.writeInt32(1, 1);
        cEdit.writeByteArray(2, objOut.toByteArray());
        cEdit.flush();

        ByteArrayOutputStream batchOut = new ByteArrayOutputStream();
        CodedOutputStream cBatch = CodedOutputStream.newInstance(batchOut);
        cBatch.writeInt32(1, 3);
        cBatch.writeInt32(2, 7);
        cBatch.writeByteArray(3, editOut.toByteArray());
        cBatch.flush();

        ByteArrayOutputStream wrapOut = new ByteArrayOutputStream();
        CodedOutputStream cWrap = CodedOutputStream.newInstance(wrapOut);
        cWrap.writeByteArray(21, batchOut.toByteArray());
        cWrap.flush();

        assertArrayEquals(wrapOut.toByteArray(), imeBytes);
    }

    @Test
    public void framedStreamHandlesSplitReadsAndMultipleMessages() throws Exception {
        byte[] msg1 = new byte[200];
        for (int i = 0; i < msg1.length; i++) {
            msg1[i] = (byte) i;
        }
        byte[] msg2 = "hello-casthub".getBytes(StandardCharsets.UTF_8);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ProtoWriter.writeFramedMessage(out, msg1);
        ProtoWriter.writeFramedMessage(out, msg2);

        // Force 1-byte-at-a-time reads to simulate fragmented TLS packets across varints
        InputStream oneByteStream = new FilterInputStream(new ByteArrayInputStream(out.toByteArray())) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int v = super.read();
                if (v < 0) return -1;
                b[off] = (byte) v;
                return 1;
            }
        };

        assertArrayEquals(msg1, ProtoReader.readFramedMessage(oneByteStream));
        assertArrayEquals(msg2, ProtoReader.readFramedMessage(oneByteStream));
        assertNull(ProtoReader.readFramedMessage(oneByteStream));
    }

    @Test
    public void voiceMessagesRoundTripMatchExpectedFields() throws Exception {
        RemoteMessages.RemoteMessage begin = RemoteMessages.RemoteMessage.voiceBegin(42);
        RemoteMessages.RemoteMessage decodedBegin = RemoteMessages.RemoteMessage.decode(begin.encode());
        assertEquals(42, decodedBegin.remoteVoiceBegin.sessionId);

        byte[] pcm = new byte[] { 1, 2, 3, 4, (byte) 0xFF, 0x7F };
        RemoteMessages.RemoteMessage payload = RemoteMessages.RemoteMessage.voicePayload(42, pcm);
        RemoteMessages.RemoteMessage decodedPayload = RemoteMessages.RemoteMessage.decode(payload.encode());
        assertEquals(42, decodedPayload.remoteVoicePayload.sessionId);
        assertArrayEquals(pcm, decodedPayload.remoteVoicePayload.samples);

        RemoteMessages.RemoteMessage end = RemoteMessages.RemoteMessage.voiceEnd(42);
        RemoteMessages.RemoteMessage decodedEnd = RemoteMessages.RemoteMessage.decode(end.encode());
        assertEquals(42, decodedEnd.remoteVoiceEnd.sessionId);
    }

    @Test
    public void keyCodeMappingAndShowRequestDecodeCoverCompatPaths() throws Exception {
        assertEquals(29, RemoteMessages.keyCodeForChar('a'));
        assertEquals(29, RemoteMessages.keyCodeForCharNormalized('\u00C1'));
        assertEquals(42, RemoteMessages.keyCodeForCharNormalized('\u00F1'));
        assertEquals(62, RemoteMessages.keyCodeForCharNormalized(' '));
        assertEquals(0, RemoteMessages.keyCodeForCharNormalized('\u20AC'));

        ByteArrayOutputStream statusOut = new ByteArrayOutputStream();
        CodedOutputStream cStatus = CodedOutputStream.newInstance(statusOut);
        cStatus.writeInt32(1, 9);
        cStatus.writeString(2, "hola");
        cStatus.flush();

        ByteArrayOutputStream reqOut = new ByteArrayOutputStream();
        CodedOutputStream cReq = CodedOutputStream.newInstance(reqOut);
        cReq.writeByteArray(2, statusOut.toByteArray());
        cReq.flush();

        ByteArrayOutputStream msgOut = new ByteArrayOutputStream();
        CodedOutputStream cMsg = CodedOutputStream.newInstance(msgOut);
        cMsg.writeByteArray(22, reqOut.toByteArray());
        cMsg.flush();

        RemoteMessages.RemoteMessage decoded = RemoteMessages.RemoteMessage.decode(msgOut.toByteArray());
        assertTrue(decoded.hasImeShowRequest);
        assertEquals(9, decoded.showRequestFieldCounter);
        assertTrue(decoded.hasShowRequestFieldValue);
        assertEquals("hola", decoded.showRequestFieldValue);

        assertTrue(YoutubeQueueClient.isOfficialYoutubePackage("com.google.android.youtube.tv"));
        assertFalse(YoutubeQueueClient.isOfficialYoutubePackage("com.liskovsoft.smarttubetv.beta"));
        assertTrue(YoutubeQueueClient.isYoutubeOrSmartTubePackage("com.liskovsoft.smarttubetv.beta"));
    }
}
