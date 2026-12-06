package com.pandora.coreservice.security;

import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import jakarta.servlet.FilterChain;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.spec.SecretKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SecurityRequestLimitsTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final SecurityRequestLimits limits = new SecurityRequestLimits(redis,
            new SecretKeySpec(Base64.getDecoder().decode("MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE="),
                    "HmacSHA256"));

    @Test
    @SuppressWarnings("unchecked")
    void equivalentIpv6AddressesUseTheSameOpaqueFixedWindowKey() {
        when(redis.execute(anyScript(), anyList(), eq("60000"), eq("20"))).thenReturn(0L, 1001L);
        limits.loginSource("2001:db8::1");
        var limited = assertThrows(SecurityRateLimitException.class, () -> limits.loginSource("2001:0db8:0:0:0:0:0:1"));
        assertThat(limited.retryAfterSeconds()).isEqualTo(2);
        var keys = ArgumentCaptor.forClass(List.class);
        verify(redis, times(2)).execute(anyScript(), keys.capture(), eq("60000"), eq("20"));
        assertThat(keys.getAllValues()).hasSize(2).containsOnly(keys.getValue());
        assertThat((String) keys.getValue().getFirst())
                .matches("solips:security:v1:login:source:[0-9a-f]{64}");
    }

    @Test
    void transportErrorsAndIndeterminateResultsDenyTrustedFaceRequests() {
        var id = UUID.randomUUID();
        when(redis.execute(anyScript(), eq(List.of("solips:security:v1:face:device:" + id)), eq("60000"), eq("10")))
                .thenReturn(null).thenThrow(new RedisConnectionFailureException("test"));
        for (int i = 0; i < 2; i++) {
            assertThat(assertThrows(AppException.class, () -> limits.faceDevice(id)).getErrorCode())
                    .isEqualTo(ErrorCode.SECURITY_ENFORCEMENT_UNAVAILABLE);
        }
    }

    @Test
    void failureAndSuccessUseTheSameCanonicalAccountKeyAndPreserveLockDecisions() {
        var id = UUID.randomUUID();
        var key = List.of("solips:security:v1:login:account:" + id);
        when(redis.execute(anyScript(), eq(key), eq("check"), eq("900000"), eq("5"))).thenReturn(0L, 1L);
        when(redis.execute(anyScript(), eq(key), eq("failure"), eq("900000"), eq("5"))).thenReturn(2L);
        when(redis.execute(anyScript(), eq(key), eq("success"), eq("900000"), eq("5"))).thenReturn(1L, 0L);
        assertThat(limits.accountLocked(id)).isFalse();
        assertThat(limits.finishCredentialCheck(id, false)).isEqualTo(SecurityRequestLimits.CredentialDecision.NEWLY_LOCKED);
        assertThat(limits.accountLocked(id)).isTrue();
        assertThat(limits.finishCredentialCheck(id, true)).isEqualTo(SecurityRequestLimits.CredentialDecision.LOCKED);
        assertThat(limits.finishCredentialCheck(id, true)).isEqualTo(SecurityRequestLimits.CredentialDecision.UNLOCKED);
    }

    @Test
    @SuppressWarnings("unchecked")
    void loginQuotaResponseHasExactRetryAfterAndSkipsTheHandler() throws Exception {
        ObjectProvider<SecurityRequestLimits> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(limits);
        when(redis.execute(anyScript(), anyList(), eq("60000"), eq("20"))).thenReturn(59_501L);
        var mapper = new ObjectMapper();
        var filter = new LoginRequestLimitFilter(provider, mapper);
        var request = new MockHttpServletRequest("POST", "/app/api/auth/login");
        request.setContextPath("/app");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("60");
        assertThat(mapper.readTree(response.getContentAsString()).get("code").intValue()).isEqualTo(1038);
        verifyNoInteractions(chain);
    }

    private static RedisScript<Long> anyScript() {
        return any();
    }
}
