package local.minio.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.PowerManager;
import android.util.Base64;
import java.net.Inet4Address;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.LinkedHashSet;
import java.util.Set;

final class Settings {
    static final String USER = "minioadmin";
    static final int API_PORT = 9000;
    static final int CONSOLE_PORT = 9001;

    static synchronized String password(Context context) {
        if (!BuildDefaults.PASSWORD_B64.isEmpty()) {
            return new String(Base64.decode(BuildDefaults.PASSWORD_B64, Base64.DEFAULT), StandardCharsets.UTF_8);
        }
        SharedPreferences preferences = context.getSharedPreferences("minio", Context.MODE_PRIVATE);
        String password = preferences.getString("password", null);
        if (password != null) {
            return password;
        }
        byte[] entropy = new byte[24];
        new SecureRandom().nextBytes(entropy);
        password = Base64.encodeToString(entropy, Base64.NO_WRAP | Base64.NO_PADDING | Base64.URL_SAFE);
        if (!preferences.edit().putString("password", password).commit()) {
            throw new IllegalStateException("无法保存 MinIO 密码");
        }
        return password;
    }

    static boolean wantsServer(Context context) {
        return context.getSharedPreferences("minio", Context.MODE_PRIVATE)
                .getBoolean("server_requested", false);
    }

    static void setServerRequested(Context context, boolean requested) {
        context.getSharedPreferences("minio", Context.MODE_PRIVATE).edit()
                .putBoolean("server_requested", requested)
                .commit();
    }

    static boolean ignoresBatteryOptimizations(Context context) {
        return context.getSystemService(PowerManager.class)
                .isIgnoringBatteryOptimizations(context.getPackageName());
    }

    static Set<String> lanAddresses(Context context) {
        Set<String> addresses = new LinkedHashSet<>();
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) {
            return addresses;
        }
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            LinkProperties properties = manager.getLinkProperties(network);
            if (capabilities == null || properties == null
                    || !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                continue;
            }
            for (LinkAddress link : properties.getLinkAddresses()) {
                if (link.getAddress() instanceof Inet4Address && !link.getAddress().isLoopbackAddress()) {
                    addresses.add(link.getAddress().getHostAddress());
                }
            }
        }
        return addresses;
    }
}
