package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Request;
import okhttp3.WebSocket;
import okio.ByteString;

/**
 * 1.0.11 — 안경 사진 인식 버그 수정: Live 세션에 사진을 넣을 때
 * realtimeInput 을 따로 두 번 보내던 것을, Live API 규격의 clientContent 한 차례
 * (turns: [{role: user, parts: [inlineData(jpeg), text(질문)]}], turnComplete: true)로 보내는지 검증한다.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GeminiLiveImageTurnTest {

    private static final byte[] JPEG = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x01, 0x02, 0x03,
            (byte) 0xFF, (byte) 0xD9};
    private static final String QUESTION = "이게 뭐야?";

    /** 보낸 문자열만 모아 두는 가짜 WebSocket. */
    private static final class FakeSocket implements WebSocket {
        final List<String> sent = new ArrayList<>();

        @Override
        public Request request() {
            return new Request.Builder().url("https://generativelanguage.googleapis.com/ws").build();
        }

        @Override
        public long queueSize() {
            return 0;
        }

        @Override
        public boolean send(String text) {
            sent.add(text);
            return true;
        }

        @Override
        public boolean send(ByteString bytes) {
            sent.add("bytes:" + bytes.size());
            return true;
        }

        @Override
        public boolean close(int code, String reason) {
            return true;
        }

        @Override
        public void cancel() {
        }
    }

    private static GeminiLiveClient clientWith(FakeSocket socket, boolean ready) throws Exception {
        GeminiLiveClient client = new GeminiLiveClient(
                "test-key", "gemini-3.8-live", "prompt", "", true, null);
        Field socketField = GeminiLiveClient.class.getDeclaredField("socket");
        socketField.setAccessible(true);
        socketField.set(client, socket);
        Field readyField = GeminiLiveClient.class.getDeclaredField("ready");
        readyField.setAccessible(true);
        readyField.setBoolean(client, ready);
        return client;
    }

    @Test
    public void sendImageSendsOneCompletedClientContentTurn() throws Exception {
        FakeSocket socket = new FakeSocket();
        GeminiLiveClient client = clientWith(socket, true);

        assertTrue(client.sendImage(JPEG, QUESTION));

        assertEquals("메시지는 한 번만 보낸다(사진·질문을 따로 두 번 보내지 않는다)", 1, socket.sent.size());
        JSONObject root = new JSONObject(socket.sent.get(0));
        assertFalse("realtimeInput.video 로 보내지 않는다", root.has("realtimeInput"));
        JSONObject content = root.getJSONObject("clientContent");
        assertTrue("이 턴은 완료됐다고 알린다(turnComplete=true)",
                content.optBoolean("turnComplete", false));

        JSONArray turns = content.getJSONArray("turns");
        assertEquals(1, turns.length());
        JSONObject turn = turns.getJSONObject(0);
        assertEquals("user", turn.getString("role"));
        JSONArray parts = turn.getJSONArray("parts");
        assertEquals("사진 파트 + 질문 파트", 2, parts.length());

        JSONObject inline = parts.getJSONObject(0).getJSONObject("inlineData");
        assertEquals("image/jpeg", inline.getString("mimeType"));
        assertArrayEquals("사진 원본 바이트가 그대로 base64 로 실린다", JPEG,
                Base64.decode(inline.getString("data"), Base64.NO_WRAP));

        String text = parts.getJSONObject(1).getString("text");
        assertTrue("질문 문장이 들어간다: " + text, text.contains(QUESTION));
    }

    @Test
    public void buildImageTurnHasLiveApiShape() throws Exception {
        JSONObject root = new JSONObject(GeminiLiveClient.buildImageTurn(JPEG, QUESTION));
        assertEquals(1, root.length());
        JSONObject content = root.getJSONObject("clientContent");
        assertEquals(2, content.length());
        assertTrue(content.getBoolean("turnComplete"));
        JSONArray parts = content.getJSONArray("turns").getJSONObject(0).getJSONArray("parts");
        assertNotNull(parts.getJSONObject(0).getJSONObject("inlineData"));
        assertEquals("text", parts.getJSONObject(1).names().getString(0));
    }

    @Test
    public void blankQuestionFallsBackToDefaultQuestion() throws Exception {
        FakeSocket socket = new FakeSocket();
        GeminiLiveClient client = clientWith(socket, true);

        assertTrue(client.sendImage(JPEG, "   "));

        String text = new JSONObject(socket.sent.get(0)).getJSONObject("clientContent")
                .getJSONArray("turns").getJSONObject(0)
                .getJSONArray("parts").getJSONObject(1).getString("text");
        assertTrue("기본 질문으로 묻는다: " + text, text.contains("방금 안경 카메라로 찍은 사진"));
    }

    @Test
    public void sendImageFailsWhenNotReadyOrPhotoEmpty() throws Exception {
        FakeSocket socket = new FakeSocket();
        GeminiLiveClient notReady = clientWith(socket, false);
        assertFalse("초기화 전에는 보내지 않는다", notReady.sendImage(JPEG, QUESTION));

        GeminiLiveClient ready = clientWith(socket, true);
        assertFalse("빈 사진은 보내지 않는다", ready.sendImage(new byte[0], QUESTION));
        assertFalse("null 사진은 보내지 않는다", ready.sendImage(null, QUESTION));
        assertTrue(socket.sent.isEmpty());
    }

    @Test
    public void realtimeVideoStaysForPhoneCameraFrames() throws Exception {
        FakeSocket socket = new FakeSocket();
        GeminiLiveClient client = clientWith(socket, true);

        assertTrue("📹 폰 카메라 실시간 프레임은 기존 realtimeInput.video 경로 그대로",
                client.sendVideoFrame(JPEG));
        JSONObject root = new JSONObject(socket.sent.get(0));
        assertTrue(root.has("realtimeInput"));
        assertEquals("image/jpeg",
                root.getJSONObject("realtimeInput").getJSONObject("video").getString("mimeType"));
    }
}
