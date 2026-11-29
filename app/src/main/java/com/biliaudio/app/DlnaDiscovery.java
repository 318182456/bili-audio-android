package com.biliaudio.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.SystemClock;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DlnaDiscovery {
    private record Lan(Network network, LinkAddress local) {}

    private DlnaDiscovery() {}

    static List<DlnaSpeaker> scan(Context context) throws IOException {
        Lan lan = lan(context);
        WifiManager wifi = context.getSystemService(WifiManager.class);
        WifiManager.MulticastLock lock = wifi == null ? null : wifi.createMulticastLock("biliaudio-dlna");
        Map<InetAddress, URI> locations = new LinkedHashMap<>();
        try (DatagramSocket socket = new DatagramSocket(null)) {
            if (lock != null) {
                lock.acquire();
            }
            lan.network().bindSocket(socket);
            socket.bind(new InetSocketAddress(lan.local().getAddress(), 0));
            socket.setSoTimeout(350);
            InetSocketAddress multicast = new InetSocketAddress("239.255.255.250", 1900);
            long start = SystemClock.elapsedRealtime();
            String[] types = {DlnaSpeaker.RENDERER, DlnaSpeaker.TRANSPORT + "1"};
            search(socket, multicast, types);
            boolean retried = false;
            byte[] buffer = new byte[4096];
            while (SystemClock.elapsedRealtime() - start < 2300 && locations.size() < 16
                    && !Thread.currentThread().isInterrupted()) {
                if (!retried && SystemClock.elapsedRealtime() - start >= 750) {
                    search(socket, multicast, types);
                    retried = true;
                }
                DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(reply);
                    InetAddress address = reply.getAddress();
                    if (address instanceof Inet4Address && !address.equals(lan.local().getAddress())
                            && sameSubnet(lan.local(), address)) {
                        String response = new String(buffer, 0, reply.getLength(), StandardCharsets.US_ASCII);
                        for (String line : response.split("\r?\n")) {
                            if (line.regionMatches(true, 0, "LOCATION:", 0, 9)) {
                                locations.putIfAbsent(address, URI.create(line.substring(9).trim()));
                                break;
                            }
                        }
                    }
                } catch (SocketTimeoutException | IllegalArgumentException ignored) {
                    // Other devices may still respond within the discovery window.
                }
            }
        } catch (IOException error) {
            throw new IOException("无法通过 Wi‑Fi 搜索音箱。请检查网络连接和 VPN 的局域网访问设置。", error);
        } finally {
            if (lock != null && lock.isHeld()) {
                lock.release();
            }
        }
        List<DlnaSpeaker> speakers = new ArrayList<>();
        long deadline = SystemClock.elapsedRealtime() + 4000;
        for (var entry : locations.entrySet()) {
            if (SystemClock.elapsedRealtime() >= deadline || Thread.currentThread().isInterrupted()) {
                break;
            }
            try {
                speakers.add(DlnaSpeaker.describe(entry.getValue(), entry.getKey(), lan.local().getAddress(),
                        lan.network().getSocketFactory()));
            } catch (IOException | IllegalArgumentException ignored) {
                // Skip stale or incompatible responses.
            }
        }
        speakers.sort(Comparator.comparing(DlnaSpeaker::name));
        return speakers;
    }

    private static void search(DatagramSocket socket, InetSocketAddress multicast, String[] types)
            throws IOException {
        for (String type : types) {
            byte[] query = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"
                    + "MAN: \"ssdp:discover\"\r\nMX: 1\r\nST: " + type + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII);
            socket.send(new DatagramPacket(query, query.length, multicast));
        }
    }

    private static Lan lan(Context context) throws IOException {
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(network);
            LinkProperties link = connectivity.getLinkProperties(network);
            // A VPN can advertise the transport type of its underlying Wi-Fi connection.
            if (link != null && capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    && (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                for (LinkAddress address : link.getLinkAddresses()) {
                    if (address.getAddress() instanceof Inet4Address) {
                        return new Lan(network, address);
                    }
                }
            }
        }
        throw new IOException("请先让手机和小爱音箱连接同一个 Wi‑Fi。");
    }

    private static boolean sameSubnet(LinkAddress local, InetAddress peer) {
        byte[] a = local.getAddress().getAddress();
        byte[] b = peer.getAddress();
        for (int bits = local.getPrefixLength(), i = 0; bits > 0; bits -= 8, i++) {
            int mask = 0xff << Math.max(0, 8 - bits);
            if (((a[i] ^ b[i]) & 0xff & mask) != 0) {
                return false;
            }
        }
        return true;
    }
}
