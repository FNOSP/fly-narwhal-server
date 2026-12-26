package com.jankinwu.flynarwhal.core.danmu.util;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Network guard for user-supplied danmu URLs.
 *
 * <p>The same check is applied before every request and again for every
 * redirect target: only http(s) is accepted, IP literals must be public, DNS
 * results must not contain private, loopback, link-local, CGNAT or cloud
 * metadata ranges, and local-only host families are rejected before DNS.
 */
public final class PublicUrlGuard {

    private static final Pattern IPV4_LITERAL = Pattern.compile("^\\d{1,3}(?:\\.\\d{1,3}){3}$");
    private static final Pattern HOSTNAME = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$");

    private PublicUrlGuard() {
    }

    public static boolean isAllowedHttpUrl(String raw) {
        if (raw == null || raw.isBlank()) return false;
        try {
            URI uri = URI.create(raw.trim());
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return false;
            String host = uri.getHost();
            if (host == null || host.isBlank()) return false;
            host = host.replace("[", "").replace("]", "").toLowerCase(Locale.ROOT);
            if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
            if (host.isEmpty() || isLocalHost(host)) return false;
            if (IPV4_LITERAL.matcher(host).matches()) return isPublicIpv4(host);
            if (host.contains(":")) return isPublicIpv6(host);
            if (!HOSTNAME.matcher(host).matches()) return false;
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (!isPublicAddress(address)) return false;
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static boolean isLocalHost(String host) {
        if (host == null) return true;
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("localhost") || h.endsWith(".localhost") || h.endsWith(".local")
                || h.endsWith(".internal") || h.endsWith(".svc") || !h.contains(".");
    }

    public static boolean isPublicAddress(InetAddress address) {
        if (address == null) return false;
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            int a = bytes[0] & 0xFF;
            int b = bytes[1] & 0xFF;
            if (a == 0 || a == 10 || a == 127) return false;
            if (a == 100 && b >= 64 && b <= 127) return false;
            if (a == 169 && b == 254) return false;
            if (a == 172 && b >= 16 && b <= 31) return false;
            if (a == 192 && b == 168) return false;
            if (a == 198 && (b == 18 || b == 19)) return false;
            if (a >= 224) return false;
            return true;
        }
        if (address instanceof Inet6Address) {
            int first = bytes[0] & 0xFF;
            if (first == 0xFF) return false;
            if ((first & 0xFE) == 0xFC) return false;
            if (first == 0xFE && (bytes[1] & 0xC0) == 0x80) return false;
            boolean mapped = true;
            for (int i = 0; i < 10; i++) if (bytes[i] != 0) mapped = false;
            if (mapped && (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF) {
                return isPublicIpv4(bytes[12] & 0xFF, bytes[13] & 0xFF, bytes[14] & 0xFF, bytes[15] & 0xFF);
            }
            return (first & 0xE0) == 0x20;
        }
        return false;
    }

    private static boolean isPublicIpv4(String host) {
        String[] p = host.split("\\.");
        if (p.length != 4) return false;
        try {
            int[] v = new int[4];
            for (int i = 0; i < 4; i++) {
                v[i] = Integer.parseInt(p[i]);
                if (v[i] < 0 || v[i] > 255) return false;
            }
            return isPublicIpv4(v[0], v[1], v[2], v[3]);
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static boolean isPublicIpv4(int a, int b, int c, int d) {
        if (a == 0 || a == 10 || a == 127) return false;
        if (a == 100 && b >= 64 && b <= 127) return false;
        if (a == 169 && b == 254) return false;
        if (a == 172 && b >= 16 && b <= 31) return false;
        if (a == 192 && b == 168) return false;
        if (a == 198 && (b == 18 || b == 19)) return false;
        if (a == 192 && b == 0 && (c == 0 || c == 2)) return false;
        if (a >= 224) return false;
        return true;
    }

    private static boolean isPublicIpv6(String host) {
        try {
            InetAddress address = InetAddress.getByName(host);
            return address instanceof Inet6Address && isPublicAddress(address);
        } catch (Exception ignored) {
            return false;
        }
    }
}
