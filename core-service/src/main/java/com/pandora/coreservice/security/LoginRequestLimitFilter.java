package com.pandora.coreservice.security;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.RequestPath;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

public class LoginRequestLimitFilter extends OncePerRequestFilter {
    private static final PathPattern LOGIN = PathPatternParser.defaultInstance.parse("/api/auth/login");
    private final ObjectProvider<SecurityRequestLimits> limits;
    private final ObjectMapper mapper;

    public LoginRequestLimitFilter(ObjectProvider<SecurityRequestLimits> limits, ObjectMapper mapper) {
        this.limits = limits;
        this.mapper = mapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || !LOGIN.matches(
                RequestPath.parse(request.getRequestURI(), request.getContextPath()).pathWithinApplication());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader(SecurityAudit.CORRELATION_HEADER, SecurityAudit.correlation(request).toString());
        try {
            var enforcement = limits.getIfAvailable();
            if (enforcement == null) throw new AppException(ErrorCode.SECURITY_ENFORCEMENT_UNAVAILABLE);
            enforcement.loginSource(request.getRemoteAddr());
        } catch (AppException ex) {
            var code = ex.getErrorCode();
            SecurityAudit.recordForRequest(request, SecurityAudit.Action.LOGIN, SecurityAudit.failure(ex));
            response.setStatus(code.getHttpStatus().value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            if (ex instanceof SecurityRateLimitException limited) {
                response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(limited.retryAfterSeconds()));
            }
            response.getWriter().write(mapper.writeValueAsString(ApiResponse.error(code)));
            return;
        }
        chain.doFilter(request, response);
        if (response.getStatus() == HttpServletResponse.SC_BAD_REQUEST) {
            SecurityAudit.recordForRequest(request, SecurityAudit.Action.LOGIN, SecurityAudit.Outcome.FAILED);
        }
    }
}
