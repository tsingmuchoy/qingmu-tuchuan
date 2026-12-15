package com.qingmu.tuchuan;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;

/**
 * 相机热点连接（入口①相机 AP 模式）。
 * API 29+ 用 WifiNetworkSpecifier 发起（系统弹确认框）；低版本降级：回调 onUnavailable，
 * UI 提示用户去系统 Wi-Fi 设置手动连相机热点，连上后走 findCameraNetwork() 兜底找 Network。
 * 拿到 Network 后仅 PtpIpClient 的 Socket 经该 Network 创建，
 * 保证流量只走相机热点（手机同时连着互联网也不会串）。
 * 入口②「连接至 PC」/STA 模式不需要本类：手机与相机同在一个局域网，直接用相机 IP 连。
 */
public class CameraWifi {

    public interface Callback {
        void onAvailable(Network network);
        void onLost();
        /** specifier 路线不可用（低版本/被拒），UI 应引导系统设置手动连接 */
        void onUnavailable(String reason);
    }

    private final ConnectivityManager cm;
    private ConnectivityManager.NetworkCallback cb;
    private volatile Network network;

    public CameraWifi(Context ctx) {
        cm = (ConnectivityManager) ctx.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    public Network getNetwork() { return network; }

    public synchronized void connect(String ssid, String password, Callback callback) {
        disconnect();
        if (Build.VERSION.SDK_INT < 29) {
            Diag.op("WIFI", "API<29 无 WifiNetworkSpecifier，降级：请去系统设置手动连相机热点");
            callback.onUnavailable("系统版本低于 Android 10，请在系统 Wi-Fi 设置里手动连接相机热点后回到本页点「连接」");
            return;
        }
        if (cm == null) { callback.onUnavailable("系统 Wi-Fi 服务不可用"); return; }
        try {
            WifiNetworkSpecifier spec = new WifiNetworkSpecifier.Builder()
                    .setSsid(ssid).setWpa2Passphrase(password).build();
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(spec).build();
            cb = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network n) {
                    synchronized (CameraWifi.this) {
                        if (cb != this) return;
                        network = n;
                    }
                    Diag.op("WIFI", "已连上相机热点，仅相机连接使用该网络");
                    callback.onAvailable(n);
                }
                @Override public void onLost(Network n) {
                    synchronized (CameraWifi.this) {
                        if (cb != this || !n.equals(network)) return;
                        network = null;
                    }
                    callback.onLost();
                }
                @Override public void onUnavailable() {
                    synchronized (CameraWifi.this) {
                        if (cb != this) return;
                        cb = null;
                        network = null;
                    }
                    callback.onUnavailable("未接入相机热点：检查相机 Wi-Fi、密码，并确认系统弹窗");
                }
            };
            cm.requestNetwork(req, cb, 35000);
        } catch (IllegalArgumentException | SecurityException e) {
            disconnect();
            Diag.op("WIFI", "热点请求未建立：" + e.getClass().getSimpleName());
            callback.onUnavailable("无法发起热点连接，请检查 Wi-Fi 权限和密码，或在系统设置手动连接");
        }
    }

    /** 低版本/手动连热点后的兜底：在已连接的 Wi-Fi 网络里找一个（STA/手动场景） */
    public Network findWifiNetwork(String host) {
        if (cm == null) return null;
        try {
            java.net.InetAddress address = java.net.InetAddress.getByName(host);
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                android.net.LinkProperties link = cm.getLinkProperties(n);
                if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || link == null) continue;
                for (android.net.RouteInfo route : link.getRoutes()) {
                    if (!route.hasGateway() && !route.isDefaultRoute()
                            && route.getDestination().contains(address)) return n;
                }
            }
        } catch (java.net.UnknownHostException ignored) {}
        return null;
    }

    public Network findWifiNetwork() {
        if (cm == null) return null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
        }
        return null;
    }

    public synchronized void disconnect() {
        if (cb != null && cm != null) {
            try { cm.unregisterNetworkCallback(cb); } catch (Exception ignore) {}
            cb = null;
        }
        network = null;
    }
}
