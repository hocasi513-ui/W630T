package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * 1.0.4 — 위치 조회 도우미(독립 모듈).
 *
 * <p>GPS·네트워크 공급자의 {@code lastKnownLocation} 중 가장 최근(같은 시각이면 정확도가 좋은)
 * 위치를 고르고, 더 최신 위치가 필요하면 한 번만 위치 갱신을 요청한다.
 * 권한 확인은 부르는 쪽(주변·길 안내 화면)이 먼저 한다.
 */
public final class LocationHelper {

    private LocationHelper() {
    }

    /** 켜져 있는 공급자들의 마지막으로 알려진 위치 중 가장 좋은 것. 없으면 null. */
    @SuppressLint("MissingPermission")
    public static Location bestLastKnown(LocationManager manager) {
        if (manager == null) {
            return null;
        }
        List<Location> locations = new ArrayList<>();
        try {
            List<String> providers = manager.getProviders(true);
            if (providers != null) {
                for (String provider : providers) {
                    try {
                        Location location = manager.getLastKnownLocation(provider);
                        if (location != null) {
                            locations.add(location);
                        }
                    } catch (SecurityException | IllegalArgumentException ignored) {
                        // 이 공급자의 위치를 읽을 수 없으면 건너뛴다.
                    }
                }
            }
        } catch (SecurityException | IllegalArgumentException ignored) {
        }
        return pickBest(locations);
    }

    /** 여러 위치 중 가장 최근 것을 고른다. 시각이 같으면 정확도(작을수록 좋음)가 좋은 것을 고른다. */
    public static Location pickBest(List<Location> locations) {
        Location best = null;
        if (locations == null) {
            return null;
        }
        for (Location location : locations) {
            if (location == null) {
                continue;
            }
            if (best == null) {
                best = location;
                continue;
            }
            if (location.getTime() > best.getTime()) {
                best = location;
            } else if (location.getTime() == best.getTime()
                    && location.getAccuracy() < best.getAccuracy()) {
                best = location;
            }
        }
        return best;
    }

    /**
     * GPS·네트워크 공급자에 최신 위치 한 번을 요청한다. 요청을 하나라도 보냈으면 true.
     * 결과는 listener.onLocationChanged 로 전달된다.
     */
    @SuppressLint("MissingPermission")
    public static boolean requestSingleFix(final LocationManager manager,
                                           final LocationListener listener) {
        if (manager == null || listener == null) {
            return false;
        }
        boolean requested = false;
        final android.os.Handler mainHandler = new android.os.Handler(Looper.getMainLooper());
        String[] providers = {LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER};
        for (final String provider : providers) {
            try {
                if (!manager.isProviderEnabled(provider)) {
                    continue;
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    manager.getCurrentLocation(provider, null, new Executor() {
                        @Override
                        public void execute(Runnable command) {
                            mainHandler.post(command);
                        }
                    }, new Consumer<Location>() {
                        @Override
                        public void accept(final Location location) {
                            if (location != null) {
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        listener.onLocationChanged(location);
                                    }
                                });
                            }
                        }
                    });
                } else {
                    manager.requestSingleUpdate(provider, listener, Looper.getMainLooper());
                }
                requested = true;
            } catch (SecurityException e) {
                return false;
            } catch (IllegalArgumentException | IllegalStateException e) {
                // 이 기기에 없는 공급자면 건너뛴다.
            }
        }
        return requested;
    }

    /** 이 화면에서 건 위치 갱신 요청을 모두 멈춘다. */
    @SuppressLint("MissingPermission")
    public static void stopUpdates(LocationManager manager, LocationListener listener) {
        if (manager == null || listener == null) {
            return;
        }
        try {
            manager.removeUpdates(listener);
        } catch (SecurityException | IllegalArgumentException ignored) {
        }
    }

    /** 공급자 이름을 화면용 짧은 말로 바꾼다. */
    public static String providerLabel(String provider) {
        if (LocationManager.GPS_PROVIDER.equals(provider)) {
            return "GPS";
        }
        if (LocationManager.NETWORK_PROVIDER.equals(provider)) {
            return "네트워크";
        }
        if (provider == null || provider.isEmpty()) {
            return "위치";
        }
        return provider;
    }
}
