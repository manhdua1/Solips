package com.pandora.coreservice.security;

import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;

public final class SecurityRateLimitException extends AppException {
    private final long retryAfterSeconds;

    SecurityRateLimitException(long retryAfterSeconds) {
        super(ErrorCode.SECURITY_RATE_LIMIT);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
