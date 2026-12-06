package com.pandora.coreservice.security;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

import java.util.UUID;

public record AccountSession(UUID userId, long version) {
    static final String VERSION_CLAIM = "sv";

    public static AccountSession from(Jwt jwt) {
        String subject = jwt.getSubject();
        Object version = jwt.getClaim(VERSION_CLAIM);
        if (subject != null && (version instanceof Integer || version instanceof Long)) {
            long value = ((Number) version).longValue();
            try {
                UUID id = UUID.fromString(subject);
                if (value >= 0 && id.toString().equalsIgnoreCase(subject)) {
                    return new AccountSession(id, value);
                }
            } catch (IllegalArgumentException ignored) {
                // Reject malformed account subjects along with all invalid session versions.
            }
        }
        throw invalid();
    }

    public static InvalidBearerTokenException invalid() {
        return new InvalidBearerTokenException("Invalid account session");
    }
}
