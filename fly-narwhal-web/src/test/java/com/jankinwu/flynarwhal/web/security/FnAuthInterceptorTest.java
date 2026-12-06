package com.jankinwu.flynarwhal.web.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jankinwu.flynarwhal.core.dto.response.ResultCodes;
import com.jankinwu.flynarwhal.web.service.ClientAccessLogService;
import com.jankinwu.flynarwhal.web.service.LegacyAuthSettingsService;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class FnAuthInterceptorTest {

    private FnAuthService fnAuthService;
    private LegacyAuthSettingsService legacySettings;
    private FnAuthInterceptor interceptor;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        fnAuthService = mock(FnAuthService.class);
        legacySettings = mock(LegacyAuthSettingsService.class);
        interceptor = new FnAuthInterceptor(fnAuthService, new ObjectMapper(), mock(AuthRateLimiter.class),
                mock(ClientAccessLogService.class), legacySettings);
        request = new MockHttpServletRequest();
        response = new MockHttpServletResponse();
        request.setRequestURI("/api/danmu/get");
        request.addHeader("Authx", "nonce=&timestamp=&sign=whatever");
        request.addHeader("Signx", "signx");
    }

    private void allowValidSignature() {
        when(fnAuthService.validateAuthx(any(), any(), any(), any(), any())).thenReturn(true);
    }

    @Test
    void legacyEnabledAuthenticatesAndMarksMode() throws Exception {
        when(legacySettings.isEnabled()).thenReturn(true);
        allowValidSignature();

        assertTrue(interceptor.preHandle(request, response, new Object()));
        assertEquals("legacy", response.getHeader(FnAuthInterceptor.AUTH_MODE_HEADER));
        assertEquals("legacy", request.getAttribute(FnAuthInterceptor.AUTH_MODE_ATTR));
        assertNull(request.getAttribute(FnAuthInterceptor.LEGACY_DISABLED_ATTR));
    }

    @Test
    void legacyDisabledRejectsFeatureEndpointsWith4109AndUpgradeMessage() throws Exception {
        when(legacySettings.isEnabled()).thenReturn(false);

        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, response.getStatus());
        String body = response.getContentAsString();
        assertTrue(body.contains(String.valueOf(ResultCodes.CODE_LEGACY_DISABLED)), body);
        assertTrue(body.contains("请升级客户端至最新版本"), body);
        verifyNoInteractions(fnAuthService);
    }

    @Test
    void legacyDisabledStillLetsTheVersionProbeThrough() throws Exception {
        when(legacySettings.isEnabled()).thenReturn(false);
        allowValidSignature();
        request.setRequestURI("/api/config/version");

        assertTrue(interceptor.preHandle(request, response, new Object()));
        assertEquals("legacy", response.getHeader(FnAuthInterceptor.AUTH_MODE_HEADER));
        assertEquals(Boolean.TRUE, request.getAttribute(FnAuthInterceptor.LEGACY_DISABLED_ATTR));
    }

    @Test
    void legacyDisabledVersionProbeWithBadSignatureStillRejected() throws Exception {
        when(legacySettings.isEnabled()).thenReturn(false);
        when(fnAuthService.validateAuthx(any(), any(), any(), any(), any())).thenReturn(false);
        request.setRequestURI("/api/config/version");

        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, response.getStatus());
    }

    @Test
    void fnk2RequestsSkipLegacyEntirely() throws Exception {
        request.setAttribute(ClientCodeAttributes.CLIENT_CODE, new Object());

        assertTrue(interceptor.preHandle(request, response, new Object()));
        verifyNoInteractions(fnAuthService);
    }

    @Test
    void missingAuthxRejected() throws Exception {
        request.removeHeader("Authx");

        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, response.getStatus());
    }
}
