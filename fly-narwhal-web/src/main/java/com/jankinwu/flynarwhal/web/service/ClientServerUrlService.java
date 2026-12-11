package com.jankinwu.flynarwhal.web.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;

/** Lists direct client URLs, independently of the management gateway. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientServerUrlService {

    private final Environment environment;

    @Value("${server.ssl.enabled:false}")
    private boolean sslEnabled;

    public List<String> listUrls() {
        Integer port = environment.getProperty("local.server.port", Integer.class);
        if (port == null || port <= 0) {
            return List.of();
        }
        String scheme = sslEnabled ? "https" : "http";
        List<String> urls = new ArrayList<>();
        try {
            for (NetworkInterface network : NetworkInterface.networkInterfaces().toList()) {
                if (!network.isUp() || network.isLoopback() || isContainerInterface(network.getName())) {
                    continue;
                }
                network.inetAddresses().filter(ClientServerUrlService::isClientAddress)
                        .map(address -> toUrl(scheme, address, port)).forEach(urls::add);
            }
        } catch (SocketException e) {
            log.warn("Could not enumerate all client server addresses", e);
        }
        return urls.stream().distinct().sorted().toList();
    }

    private static boolean isContainerInterface(String name) {
        return name.equals("docker0") || name.startsWith("veth") || name.matches("br-[0-9a-f]{12}");
    }

    private static boolean isClientAddress(InetAddress address) {
        return !address.isAnyLocalAddress() && !address.isLoopbackAddress()
                && !address.isLinkLocalAddress() && !address.isMulticastAddress();
    }

    static String toUrl(String scheme, InetAddress address, int port) {
        // A global IPv6 address can carry a local interface scope in Java.
        String host = address.getHostAddress().split("%", 2)[0];
        try {
            return new URI(scheme, null, host, port, null, null, null).toASCIIString();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid server address", e);
        }
    }
}
