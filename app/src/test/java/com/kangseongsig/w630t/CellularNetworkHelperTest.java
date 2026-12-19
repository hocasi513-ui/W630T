package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Application;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowConnectivityManager;
import org.robolectric.shadows.ShadowNetwork;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.net.SocketFactory;

import okhttp3.Dns;
import okhttp3.OkHttpClient;

/**
 * 0.9.5 — 5G/LTE 자동 우회(셀룰러 네트워크 라우팅) 시험.
 *
 * <ul>
 *   <li>{@code TRANSPORT_CELLULAR} + {@code NET_CAPABILITY_INTERNET} 네트워크를 요청한다</li>
 *   <li>{@link CellularNetworkHelper#acquire} 는 {@code requestNetwork} 로 비동기 요청하고 캐시하며,
 *       {@code release} 로 해제한다</li>
 *   <li>OkHttp 클라이언트에 셀룰러 소켓 팩토리와 셀룰러 DNS 를 붙이고, 셀룰러가 없으면 기본값으로 떨어진다</li>
 *   <li>{@link GeminiPhotoAsk} · {@link GeminiLiveClient} 클라이언트가 그 배선을 쓴다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class CellularNetworkHelperTest {

    private Application app;

    /** 호출 횟수를 세는 가짜 소켓 팩토리. */
    private static final class RecordingSocketFactory extends SocketFactory {
        int created;

        @Override
        public Socket createSocket() throws IOException {
            created++;
            return new Socket();
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            created++;
            return new Socket();
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort)
                throws IOException {
            created++;
            return new Socket();
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            created++;
            return new Socket();
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress,
                                   int localPort) throws IOException {
            created++;
            return new Socket();
        }
    }

    /** 시험용 5G/LTE 링크. */
    private static final class FakeLink implements CellularNetworkHelper.CellularLink {
        final RecordingSocketFactory factory = new RecordingSocketFactory();
        InetAddress[] addresses;
        String resolvedHost;
        boolean failResolve;

        @Override
        public SocketFactory socketFactory() {
            return factory;
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            resolvedHost = host;
            if (failResolve) {
                throw new UnknownHostException(host);
            }
            return addresses;
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        CellularNetworkHelper.release(app);
    }

    @After
    public void tearDown() {
        CellularNetworkHelper.release(app);
    }

    // ---- 1. 요청 내용 ----

    @Test
    public void requestAsksForCellularWithInternetCapability() {
        NetworkRequest request = CellularNetworkHelper.buildRequest();

        int[] transports = request.getTransportTypes();
        int[] capabilities = request.getCapabilities();
        assertTrue("5G/LTE(TRANSPORT_CELLULAR) 를 요청한다",
                contains(transports, NetworkCapabilities.TRANSPORT_CELLULAR));
        assertFalse("Wi-Fi 만으로는 이 요청을 만족하지 않는다",
                contains(transports, NetworkCapabilities.TRANSPORT_WIFI));
        assertTrue("NET_CAPABILITY_INTERNET 이 있는 네트워크를 요청한다",
                contains(capabilities, NetworkCapabilities.NET_CAPABILITY_INTERNET));
    }

    private static boolean contains(int[] values, int target) {
        if (values == null) {
            return false;
        }
        for (int value : values) {
            if (value == target) {
                return true;
            }
        }
        return false;
    }

    // ---- 2. 요청·캐시·해제 ----

    @Test
    public void acquireRequestsNonBlockingAndCachesAvailableCellularNetwork() {
        ConnectivityManager cm =
                (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        ShadowConnectivityManager shadow = Shadows.shadowOf(cm);
        assertFalse("처음에는 요청 없음", CellularNetworkHelper.isActive());
        assertNull("처음에는 캐시된 네트워크 없음", CellularNetworkHelper.currentNetwork());

        CellularNetworkHelper.acquire(app);
        assertTrue("acquire 는 비동기 요청을 걸어 둔다", CellularNetworkHelper.isActive());
        assertEquals(1, shadow.getNetworkCallbacks().size());

        ConnectivityManager.NetworkCallback callback =
                new ArrayList<>(shadow.getNetworkCallbacks()).get(0);
        Network cellular = ShadowNetwork.newInstance(17);
        callback.onAvailable(cellular);
        assertSame("onAvailable 이 오면 그 네트워크를 캐시한다",
                cellular, CellularNetworkHelper.currentNetwork());

        callback.onLost(cellular);
        assertNull("onLost 면 캐시를 비운다(기본망으로 떨어짐)", CellularNetworkHelper.currentNetwork());

        callback.onAvailable(cellular);
        assertSame(cellular, CellularNetworkHelper.currentNetwork());
        callback.onUnavailable();
        assertNull("onUnavailable 이어도 캐시는 비어 있다", CellularNetworkHelper.currentNetwork());

        CellularNetworkHelper.release(app);
        assertFalse("release 뒤에는 요청이 끝난다", CellularNetworkHelper.isActive());
        assertNull(CellularNetworkHelper.currentNetwork());
        assertEquals("NetworkCallback 도 해제한다", 0, shadow.getNetworkCallbacks().size());
    }

    @Test
    public void acquireTwiceKeepsSingleRequestAndReleaseIsIdempotent() {
        ConnectivityManager cm =
                (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        ShadowConnectivityManager shadow = Shadows.shadowOf(cm);
        CellularNetworkHelper.acquire(app);
        CellularNetworkHelper.acquire(app);
        assertEquals("이미 요청 중이면 두 번 등록하지 않는다", 1, shadow.getNetworkCallbacks().size());
        CellularNetworkHelper.release(app);
        CellularNetworkHelper.release(app);
        assertEquals(0, shadow.getNetworkCallbacks().size());
        assertFalse(CellularNetworkHelper.isActive());
    }

    // ---- 3. OkHttp 배선 ----

    @Test
    public void okHttpClientUsesCellularSocketFactoryAndDns() throws Exception {
        final FakeLink link = new FakeLink();
        InetAddress address = InetAddress.getByAddress(new byte[]{10, 1, 2, 3});
        link.addresses = new InetAddress[]{address};

        OkHttpClient client = CellularNetworkHelper.applyTo(new OkHttpClient.Builder(),
                new CellularNetworkHelper.LinkProvider() {
                    @Override
                    public CellularNetworkHelper.CellularLink get() {
                        return link;
                    }
                }).build();

        assertTrue("셀룰러 소켓 팩토리가 붙는다",
                client.socketFactory() instanceof CellularNetworkHelper.CellularSocketFactory);
        assertTrue("셀룰러 DNS 가 붙는다",
                client.dns() instanceof CellularNetworkHelper.CellularDns);

        Socket socket = client.socketFactory().createSocket();
        assertNotNull(socket);
        assertEquals("소켓은 셀룰러 네트워크의 SocketFactory 로 만든다", 1, link.factory.created);

        List<InetAddress> resolved = client.dns().lookup("generativelanguage.googleapis.com");
        assertEquals("DNS 는 셀룰러 네트워크에서 조회한다",
                "generativelanguage.googleapis.com", link.resolvedHost);
        assertEquals(Collections.singletonList(address), resolved);
    }

    @Test
    public void okHttpClientFallsBackToDefaultWhenCellularUnavailable() throws Exception {
        OkHttpClient client = CellularNetworkHelper.applyTo(new OkHttpClient.Builder(),
                new CellularNetworkHelper.LinkProvider() {
                    @Override
                    public CellularNetworkHelper.CellularLink get() {
                        return null;
                    }
                }).build();

        assertTrue(client.socketFactory() instanceof CellularNetworkHelper.CellularSocketFactory);
        assertTrue(client.dns() instanceof CellularNetworkHelper.CellularDns);

        Socket socket = client.socketFactory().createSocket();
        assertNotNull("셀룰러가 없으면 기본 소켓 팩토리로 소켓을 만든다", socket);
        assertFalse("아직 연결되지 않은 새 소켓", socket.isConnected());
        socket.close();

        List<InetAddress> local = client.dns().lookup("localhost");
        assertFalse("셀룰러가 없으면 시스템 DNS 로 조회한다", local.isEmpty());
        assertTrue(local.get(0).isLoopbackAddress());
    }

    @Test
    public void dnsFailureOnCellularIsReportedNotSwallowed() {
        final FakeLink link = new FakeLink();
        link.failResolve = true;
        OkHttpClient client = CellularNetworkHelper.applyTo(new OkHttpClient.Builder(),
                new CellularNetworkHelper.LinkProvider() {
                    @Override
                    public CellularNetworkHelper.CellularLink get() {
                        return link;
                    }
                }).build();
        try {
            client.dns().lookup("generativelanguage.googleapis.com");
            fail("셀룰러 DNS 조회 실패는 그대로 알려야 한다");
        } catch (UnknownHostException expected) {
            assertEquals("generativelanguage.googleapis.com", expected.getMessage());
        }
    }

    // ---- 4. Gemini 클라이언트가 이 배선을 쓴다 ----

    @Test
    public void geminiPhotoAskAndLiveClientUseCellularBypassWiring() {
        OkHttpClient photo = GeminiPhotoAsk.createHttpClient();
        assertTrue("사진 질문(REST)은 셀룰러 소켓 팩토리를 쓴다",
                photo.socketFactory() instanceof CellularNetworkHelper.CellularSocketFactory);
        assertTrue("사진 질문(REST)은 셀룰러 DNS 를 쓴다",
                photo.dns() instanceof CellularNetworkHelper.CellularDns);

        GeminiLiveClient live = new GeminiLiveClient("test-key", Prefs.DEFAULT_MODEL, "", "", false, null);
        OkHttpClient liveHttp = live.httpClient();
        assertTrue("라이브 WebSocket 도 셀룰러 소켓 팩토리를 쓴다",
                liveHttp.socketFactory() instanceof CellularNetworkHelper.CellularSocketFactory);
        assertTrue("라이브 WebSocket 도 셀룰러 DNS 를 쓴다",
                liveHttp.dns() instanceof CellularNetworkHelper.CellularDns);
        assertEquals("읽기 타임아웃은 WebSocket 용 0 그대로",
                0, liveHttp.readTimeoutMillis());
    }
}
