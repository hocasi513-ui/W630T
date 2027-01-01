package com.kangseongsig.w630t;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.util.Log;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import javax.net.SocketFactory;

import okhttp3.Dns;
import okhttp3.OkHttpClient;

/**
 * 0.9.5 — 안경 실시간 화면 AP 모드에서 Gemini 통신을 5G/LTE(셀룰러)로 내보내는 작은 도우미.
 *
 * <p>안경 핫스팟({@code W630T_…})에 {@link android.net.wifi.WifiNetworkSpecifier} 로 붙으면
 * 앱의 기본 네트워크가 인터넷 없는 안경 핫스팟이 되어 Gemini REST·Live WebSocket 이 시간 초과한다
 * (0.9.4 실기기: {@code 이 장면을 묻지 못했습니다: Gemini에 연결하지 못했습니다: timeout}).
 * 그래서 AP 모드가 켜져 있는 동안 {@link ConnectivityManager#requestNetwork} 로
 * {@code TRANSPORT_CELLULAR} + {@code NET_CAPABILITY_INTERNET} 네트워크를 요청해 캐시해 두고,
 * {@link #applyTo(OkHttpClient.Builder)} 로 만든 OkHttp 클라이언트가
 * {@link Network#getSocketFactory()} 로 만든 소켓(그 5G/LTE 네트워크에만 묶인 소켓)과
 * {@link Network#getAllByName(String)} DNS 로 Gemini 와 통신하게 한다.
 *
 * <p>셀룰러 네트워크가 없으면(비행기 모드·SIM 없음) 소켓 팩토리와 DNS 모두 기본값으로 떨어져
 * 예전과 똑같이 동작한다. 요청은 {@link #acquire(Context)} 로 한 번만 하고, 안경 실시간 화면이
 * 끝나면 {#link #release(Context)} 로 해제한다. (1.0.11 — 이 도우미를 부르던 안경 실시간 화면은 제거됐지만,
 * 화면 없는 환경에서도 셀룰러 소켓을 고를 수 있어 클래스는 남긴다)
 */
public final class CellularNetworkHelper {

    private static final String TAG = "CellularNet";

    /** 시험에서 갈아 끼우는 5G/LTE 네트워크 접근자. 실제 실행에서는 {@link Network} 하나를 감싼다. */
    interface CellularLink {
        @Nullable
        SocketFactory socketFactory();

        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    /** 지금 쓸 셀룰러 연결을 돌려준다. 없으면 null(→ 기본망으로 동작). */
    interface LinkProvider {
        @Nullable
        CellularLink get();
    }

    private static final Object LOCK = new Object();
    private static ConnectivityManager manager;
    private static ConnectivityManager.NetworkCallback callback;
    private static boolean requested;
    private static volatile Network cellularNetwork;

    private CellularNetworkHelper() {
    }

    /** TRANSPORT_CELLULAR + NET_CAPABILITY_INTERNET 요청. 시험에서도 이 요청을 검사한다. */
    static NetworkRequest buildRequest() {
        return new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
    }

    /**
     * 0.9.5 — AP 모드가 시작될 때 부른다. 5G/LTE 네트워크를 비동기로 요청해 두고(비차단),
     * 이미 요청 중이면 아무 일도 하지 않는다.
     */
    public static void acquire(Context context) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        ConnectivityManager cm = (ConnectivityManager) (app != null ? app : context)
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return;
        }
        synchronized (LOCK) {
            if (requested && callback != null) {
                return;
            }
            NetworkCallbackImpl cb = new NetworkCallbackImpl();
            try {
                cm.requestNetwork(buildRequest(), cb);
            } catch (SecurityException e) {
                Log.w(TAG, "requestNetwork denied", e);
                return;
            } catch (RuntimeException e) {
                Log.w(TAG, "requestNetwork failed", e);
                return;
            }
            manager = cm;
            callback = cb;
            requested = true;
            Log.i(TAG, "requested cellular network for Gemini");
        }
    }

    /** 지금 사용할 수 있는 5G/LTE 네트워크. 아직 안 왔거나 없으면 null. */
    @Nullable
    public static Network currentNetwork() {
        return cellularNetwork;
    }

    /** 5G/LTE 네트워크 요청이 살아 있는지. */
    public static boolean isActive() {
        synchronized (LOCK) {
            return requested && callback != null;
        }
    }

    /** 안경 실시간 화면이 끝났을 때 부른다(여러 번 불러도 안전). */
    public static void release(Context context) {
        ConnectivityManager cm;
        ConnectivityManager.NetworkCallback cb;
        synchronized (LOCK) {
            cm = manager;
            if (cm == null && context != null) {
                Context app = context.getApplicationContext();
                cm = (ConnectivityManager) (app != null ? app : context)
                        .getSystemService(Context.CONNECTIVITY_SERVICE);
            }
            cb = callback;
            manager = null;
            callback = null;
            requested = false;
            cellularNetwork = null;
        }
        if (cm != null && cb != null) {
            try {
                cm.unregisterNetworkCallback(cb);
            } catch (Exception e) {
                Log.w(TAG, "unregisterNetworkCallback failed", e);
            }
        }
    }

    /** OkHttp 클라이언트에 5G/LTE 전용 소켓 팩토리와 DNS 를 붙인다(네트워크가 없으면 기본값과 같다). */
    public static OkHttpClient.Builder applyTo(OkHttpClient.Builder builder) {
        return applyTo(builder, new LinkProvider() {
            @Override
            public CellularLink get() {
                Network network = cellularNetwork;
                return network == null ? null : linkFor(network);
            }
        });
    }

    /** 시험용: 링크 공급자를 직접 지정해 같은 배선을 확인한다. */
    static OkHttpClient.Builder applyTo(OkHttpClient.Builder builder, LinkProvider provider) {
        return builder
                .socketFactory(new CellularSocketFactory(provider))
                .dns(new CellularDns(provider));
    }

    static CellularLink linkFor(final Network network) {
        return new CellularLink() {
            @Override
            public SocketFactory socketFactory() {
                return network.getSocketFactory();
            }

            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                return network.getAllByName(host);
            }
        };
    }

    private static final class NetworkCallbackImpl extends ConnectivityManager.NetworkCallback {
        @Override
        public void onAvailable(Network network) {
            cellularNetwork = network;
            Log.i(TAG, "cellular network available: " + network);
        }

        @Override
        public void onLost(Network network) {
            if (network == null || network.equals(cellularNetwork)) {
                cellularNetwork = null;
            }
            Log.w(TAG, "cellular network lost: " + network);
        }

        @Override
        public void onUnavailable() {
            cellularNetwork = null;
            Log.w(TAG, "cellular network unavailable");
        }
    }

    /** OkHttp 가 소켓을 만들 때마다 지금 쓸 셀룰러 소켓 팩토리(없으면 기본)로 만든다. */
    static final class CellularSocketFactory extends SocketFactory {
        private final LinkProvider provider;

        CellularSocketFactory(LinkProvider provider) {
            this.provider = provider;
        }

        private SocketFactory delegate() {
            LinkProvider p = provider;
            if (p != null) {
                try {
                    CellularLink link = p.get();
                    if (link != null) {
                        SocketFactory factory = link.socketFactory();
                        if (factory != null) {
                            return factory;
                        }
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "cellular socket factory unavailable", e);
                }
            }
            return SocketFactory.getDefault();
        }

        @Override
        public Socket createSocket() throws IOException {
            return delegate().createSocket();
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return delegate().createSocket(host, port);
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort)
                throws IOException {
            return delegate().createSocket(host, port, localHost, localPort);
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return delegate().createSocket(host, port);
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress,
                                   int localPort) throws IOException {
            return delegate().createSocket(address, port, localAddress, localPort);
        }
    }

    /** OkHttp DNS 조회를 지금 쓸 셀룰러 네트워크에서 한다(없으면 시스템 DNS). */
    static final class CellularDns implements Dns {
        private final LinkProvider provider;

        CellularDns(LinkProvider provider) {
            this.provider = provider;
        }

        @Override
        public List<InetAddress> lookup(String hostname) throws UnknownHostException {
            if (hostname == null) {
                throw new UnknownHostException("hostname == null");
            }
            LinkProvider p = provider;
            if (p != null) {
                CellularLink link = p.get();
                if (link != null) {
                    InetAddress[] addresses = link.resolve(hostname);
                    if (addresses != null && addresses.length > 0) {
                        return Collections.unmodifiableList(Arrays.asList(addresses));
                    }
                }
            }
            return Dns.SYSTEM.lookup(hostname);
        }
    }
}
