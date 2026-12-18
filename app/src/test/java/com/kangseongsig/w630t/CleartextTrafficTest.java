package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.security.NetworkSecurityPolicy;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * 0.8.1 — 안경 로컬 HTTP 서버(192.168.4.1 등)와 평문 HTTP로 통신할 수 있어야 한다.
 * 0.8.0 실기기에서 "Cleartext HTTP traffic to 192.168.4.1 not permitted" 로 실패한 것의 회귀 방지.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class CleartextTrafficTest {

    private static final String[] GLASSES_HOSTS = {"192.168.4.1", "192.168.31.1", "192.168.43.1"};

    @Test
    public void manifestAllowsCleartextTraffic() {
        Context app = RuntimeEnvironment.getApplication();
        ApplicationInfo info = app.getApplicationInfo();
        assertTrue("AndroidManifest application 에 android:usesCleartextTraffic=\"true\" 가 있어야 한다",
                (info.flags & ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC) != 0);
    }

    @Test
    public void networkSecurityPolicyPermitsGlassesHttpHosts() {
        NetworkSecurityPolicy policy = NetworkSecurityPolicy.getInstance();
        for (String host : GLASSES_HOSTS) {
            assertTrue("평문 HTTP 허용 대상: " + host, policy.isCleartextTrafficPermitted(host));
        }
    }

    @Test
    public void glassesServerUrlsArePlainHttp() {
        for (String ip : GLASSES_HOSTS) {
            assertEquals("http://" + ip + "/files/media.config",
                    WifiTransferProtocol.mediaConfigUrl(ip));
            assertTrue(WifiTransferProtocol.vfListUrl(ip)
                    .startsWith("http://" + ip + "/storage/sd0/C/DCIM/1/vf_list.txt"));
            assertTrue(WifiTransferProtocol.mediaFileUrl(ip, "photo_001.jpg")
                    .startsWith("http://" + ip + "/files/"));
        }
    }
}
