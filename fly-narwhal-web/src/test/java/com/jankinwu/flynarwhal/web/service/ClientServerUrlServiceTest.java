package com.jankinwu.flynarwhal.web.service;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.net.InetAddress;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientServerUrlServiceTest {

    @Test
    void formatsIpv4WithTheActualPort() throws Exception {
        assertEquals("http://192.0.2.10:5367",
                ClientServerUrlService.toUrl("http", InetAddress.getByName("192.0.2.10"), 5367));
    }

    @Test
    void bracketsIpv6AndKeepsHttpsAndPort() throws Exception {
        InetAddress address = InetAddress.getByName("2001:db8::10");
        URI url = URI.create(ClientServerUrlService.toUrl("https", address, 8443));

        assertEquals("https", url.getScheme());
        assertEquals(8443, url.getPort());
        assertEquals("[" + address.getHostAddress() + "]", url.getHost());
    }

    @Test
    void doesNotAdvertiseAnAddressWithoutAListeningPort() {
        assertTrue(new ClientServerUrlService(new MockEnvironment()).listUrls().isEmpty());
    }
}
