package com.jankinwu.flynarwhal.web.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jankinwu.flynarwhal.core.dto.response.Result;
import com.jankinwu.flynarwhal.core.dto.response.ResultCodes;
import com.jankinwu.flynarwhal.web.entity.ClientAccessLog;
import com.jankinwu.flynarwhal.web.filter.CachedBodyHttpServletRequest;
import com.jankinwu.flynarwhal.web.service.ClientAccessLogService;
import com.jankinwu.flynarwhal.web.service.LegacyAuthSettingsService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Legacy Authx/Signx authentication, kept byte-for-byte compatible for released
 * clients. Additions are passive: failed attempts feed the rate limiter, every
 * outcome feeds the access log as LEGACY, successful responses carry
 * {@code X-Fn-Auth-Mode: legacy} so new clients can detect the combination
 * "old code on a new server", and the admin switch can disable the path
 * wholesale. When disabled, the version probe stays reachable so clients can
 * still learn the server version and the {@code X-Fn-Auth-Status} it reports;
 * every other legacy request is rejected with {@code 4109} and a message that
 * old clients surface verbatim.
 */
@Component
public class FnAuthInterceptor implements HandlerInterceptor {

    public static final String AUTH_MODE_HEADER = "X-Fn-Auth-Mode";
    public static final String AUTH_MODE_LEGACY = "legacy";

    /**
     * Legacy-authorization status reported on the version probe: {@code 0} the
     * legacy path is fully available, {@code 1} it is disabled server-side.
     * Old clients ignore the header; old servers never send it.
     */
    public static final String AUTH_STATUS_HEADER = "X-Fn-Auth-Status";
    public static final String AUTH_STATUS_OK = "0";
    public static final String AUTH_STATUS_LEGACY_DISABLED = "1";

    /** Request attribute set when a disabled-legacy request is the version probe. */
    public static final String LEGACY_DISABLED_ATTR = "fnLegacyDisabled";

    /** Request attribute marking a request authenticated through this legacy path. */
    public static final String AUTH_MODE_ATTR = "fnAuthMode";

    private static final String VERSION_PROBE_PATH = "/api/config/version";

    private static final String LEGACY_DISABLED_MESSAGE =
            "授权系统已更新：旧版授权方式已停用。请升级客户端至最新版本，并在服务端管理页生成新的授权码后在设置中替换，即可恢复全部能力。";

    private final FnAuthService fnAuthService;
    private final ObjectMapper objectMapper;
    private final AuthRateLimiter rateLimiter;
    private final ClientAccessLogService accessLog;
    private final LegacyAuthSettingsService legacySettings;

    public FnAuthInterceptor(FnAuthService fnAuthService, ObjectMapper objectMapper,
                             AuthRateLimiter rateLimiter, ClientAccessLogService accessLog,
                             LegacyAuthSettingsService legacySettings) {
        this.fnAuthService = fnAuthService;
        this.objectMapper = objectMapper;
        this.rateLimiter = rateLimiter;
        this.accessLog = accessLog;
        this.legacySettings = legacySettings;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull Object handler) throws Exception {
        String path = request.getRequestURI();

        // A request already authenticated by the per-client interceptor skips legacy auth.
        if (request.getAttribute(ClientCodeAttributes.CLIENT_CODE) != null) {
            return true;
        }

        String ip = request.getRemoteAddr();
        String version = request.getHeader(ClientVersionInterceptor.CLIENT_VERSION_HEADER);

        String authx = request.getHeader("Authx");
        String signx = request.getHeader("Signx");
        if (authx != null && !authx.isBlank()) {
            boolean legacyDisabled = !legacySettings.isEnabled();
            if (legacyDisabled && !VERSION_PROBE_PATH.equals(path)) {
                accessLog.record(null, null, ClientAccessLog.MODE_LEGACY, ip, version, null,
                        ClientAccessLog.EVENT_DISABLED);
                writeBusinessError(response, HttpServletResponse.SC_UNAUTHORIZED,
                        ResultCodes.CODE_LEGACY_DISABLED, LEGACY_DISABLED_MESSAGE);
                return false;
            }
            if (rateLimiter.isBlocked(ip)) {
                accessLog.record(null, null, ClientAccessLog.MODE_LEGACY, ip, version, null,
                        ClientAccessLog.EVENT_RATE_LIMITED);
                writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "Too many failed attempts; retry later");
                return false;
            }

            byte[] body = null;
            if (request instanceof CachedBodyHttpServletRequest) {
                body = ((CachedBodyHttpServletRequest) request).getCachedBody();
            }

            boolean ok = fnAuthService.validateAuthx(authx, signx, path, request.getParameterMap(), body);
            if (ok) {
                rateLimiter.recordSuccess(ip);
                accessLog.record(null, null, ClientAccessLog.MODE_LEGACY, ip, version, null,
                        ClientAccessLog.EVENT_OK);
                response.setHeader(AUTH_MODE_HEADER, AUTH_MODE_LEGACY);
                request.setAttribute(AUTH_MODE_ATTR, AUTH_MODE_LEGACY);
                if (legacyDisabled) {
                    // Only the version probe reaches here while disabled: let the
                    // controller report X-Fn-Auth-Status: 1 on its answer.
                    request.setAttribute(LEGACY_DISABLED_ATTR, Boolean.TRUE);
                }
                return true;
            } else {
                rateLimiter.recordFailure(ip);
                accessLog.record(null, null, ClientAccessLog.MODE_LEGACY, ip, version, null,
                        ClientAccessLog.EVENT_BAD_SIGN);
                writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "Invalid Signature");
                return false;
            }
        }

        // 如果没有Authx头也没有其他验证方式，直接拒绝访问
        writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized");
        return false;
    }

    private void writeError(HttpServletResponse response, int status, String message) throws Exception {
        writeBusinessError(response, status, status, message);
    }

    /** Business errors ride an explicit code so clients can localize; the HTTP status stays 401. */
    private void writeBusinessError(HttpServletResponse response, int status, int code, String message) throws Exception {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json; charset=utf-8");
        String body = objectMapper.writeValueAsString(Result.error(code, message));
        response.getWriter().write(body);
    }
}