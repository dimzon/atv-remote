/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import java.net.Inet4Address;
import java.security.MessageDigest;

/** Ключ текущей сети и её подсеть — чтобы не проверять адреса из других сетей. */
public final class NetworkKey {
    private NetworkKey() {
    }

    /** Одно поле в БД: хэш из всего, что удалось собрать (SSID, шлюз, префикс). */
    public static String current(Context context) {
        String raw = raw(context);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(raw.getBytes());
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", hash[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return raw;
        }
    }

    /** Подсеть IPv4 для ручного сканирования, например 192.168.1.0/24. */
    public static String subnet(Context context) {
        LinkProperties lp = linkProperties(context);
        if (lp == null) {
            return null;
        }
        for (LinkAddress address : lp.getLinkAddresses()) {
            if (address.getAddress() instanceof Inet4Address && address.getPrefixLength() == 24) {
                byte[] ip = address.getAddress().getAddress();
                return (ip[0] & 0xFF) + "." + (ip[1] & 0xFF) + "." + (ip[2] & 0xFF) + ".0/24";
            }
        }
        return null;
    }

    private static String raw(Context context) {
        StringBuilder raw = new StringBuilder();
        try {
            WifiManager wifi = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                WifiInfo info = wifi.getConnectionInfo();
                String ssid = info == null ? null : info.getSSID();
                if (ssid != null && !ssid.isEmpty() && !"<unknown ssid>".equals(ssid)) {
                    raw.append(ssid);
                }
            }
        } catch (Exception ignored) {
            // SSID может быть недоступен без разрешения геолокации.
        }
        LinkProperties lp = linkProperties(context);
        if (lp != null) {
            for (RouteInfo route : lp.getRoutes()) {
                if (route.isDefaultRoute() && route.getGateway() != null) {
                    raw.append('|').append(route.getGateway().getHostAddress());
                    break;
                }
            }
            for (LinkAddress address : lp.getLinkAddresses()) {
                if (address.getAddress() instanceof Inet4Address) {
                    raw.append('/').append(address.getAddress().getHostAddress())
                            .append('/').append(address.getPrefixLength());
                    break;
                }
            }
        }
        return raw.toString();
    }

    private static LinkProperties linkProperties(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(
                    Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return null;
            }
            Network network = cm.getActiveNetwork();
            return network == null ? null : cm.getLinkProperties(network);
        } catch (Exception e) {
            return null;
        }
    }
}
