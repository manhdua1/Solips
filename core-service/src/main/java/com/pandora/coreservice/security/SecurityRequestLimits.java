package com.pandora.coreservice.security;

import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Component
public class SecurityRequestLimits {
    private static final String PREFIX = "solips:security:v1:";
    private static final long RATE_WINDOW_MS = 60_000;
    private static final long LOCK_WINDOW_MS = 900_000;
    private static final int FAILURE_LIMIT = 5;

    private static final DefaultRedisScript<Long> LIMIT = new DefaultRedisScript<>("""
            local count = redis.call('GET', KEYS[1])
            if not count then
                redis.call('SET', KEYS[1], 1, 'PX', ARGV[1])
                return 0
            end
            local ttl = redis.call('PTTL', KEYS[1])
            if ttl < 0 or ttl > tonumber(ARGV[1]) then return -1 end
            if tonumber(count) >= tonumber(ARGV[2]) then return math.max(1, ttl) end
            redis.call('INCR', KEYS[1])
            return 0
            """, Long.class);

    // The final decision is atomic: a password match cannot reset an already established lock.
    private static final DefaultRedisScript<Long> ACCOUNT = new DefaultRedisScript<>("""
            local state = redis.call('GET', KEYS[1])
            if state then
                local ttl = redis.call('PTTL', KEYS[1])
                if ttl < 0 or ttl > tonumber(ARGV[2]) then return -1 end
                if state ~= 'locked' and not tonumber(state) then return -1 end
            end
            if state == 'locked' then return 1 end
            if ARGV[1] == 'check' then return 0 end
            if ARGV[1] == 'success' then
                redis.call('DEL', KEYS[1])
                return 0
            end
            if not state then
                redis.call('SET', KEYS[1], 1, 'PX', ARGV[2])
            elseif tonumber(state) >= tonumber(ARGV[3]) - 1 then
                redis.call('SET', KEYS[1], 'locked', 'PX', ARGV[2])
                return 2
            else
                redis.call('INCR', KEYS[1])
            end
            return 0
            """, Long.class);

    public enum CredentialDecision { UNLOCKED, LOCKED, NEWLY_LOCKED }

    private final StringRedisTemplate redis;
    private final SecretKey key;

    public SecurityRequestLimits(StringRedisTemplate redis, SecretKey key) {
        this.redis = redis;
        this.key = key;
    }

    public void loginSource(String peer) {
        consume("login:source:" + sourceSubject(peer), 20);
    }

    public void faceSource(String peer) {
        consume("face:source:" + sourceSubject(peer), 10);
    }

    public void faceActor(UUID actorId) {
        consume("face:account:" + actorId, 10);
    }

    public void faceDevice(UUID deviceId) {
        consume("face:device:" + deviceId, 10);
    }

    public boolean accountLocked(UUID accountId) {
        return account(accountId, "check") == CredentialDecision.LOCKED;
    }

    public CredentialDecision finishCredentialCheck(UUID accountId, boolean valid) {
        return account(accountId, valid ? "success" : "failure");
    }

    private CredentialDecision account(UUID accountId, String operation) {
        long result = execute(ACCOUNT, "login:account:" + accountId, operation,
                Long.toString(LOCK_WINDOW_MS), Integer.toString(FAILURE_LIMIT));
        if (result == 0) return CredentialDecision.UNLOCKED;
        if (result == 1) return CredentialDecision.LOCKED;
        if (result == 2 && operation.equals("failure")) return CredentialDecision.NEWLY_LOCKED;
        throw unavailable();
    }

    private void consume(String subject, int budget) {
        long remaining = execute(LIMIT, subject, Long.toString(RATE_WINDOW_MS), Integer.toString(budget));
        if (remaining > RATE_WINDOW_MS) throw unavailable();
        if (remaining > 0) throw new SecurityRateLimitException((remaining + 999) / 1000);
    }

    private long execute(DefaultRedisScript<Long> script, String subject, String... arguments) {
        Long result;
        try {
            result = redis.execute(script, List.of(PREFIX + subject), (Object[]) arguments);
        } catch (DataAccessException | IllegalStateException ex) {
            throw unavailable();
        }
        if (result == null || result < 0) throw unavailable();
        return result;
    }

    private String sourceSubject(String peer) {
        // Only servlet-provided numeric literals are accepted. Never resolve names or inspect headers.
        String canonical = "unknown";
        if (peer != null) {
            String literal = peer.split("%", 2)[0];
            if (literal.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")
                    || (literal.contains(":") && literal.matches("[0-9a-fA-F:.]{2,45}"))) {
                try {
                    canonical = HexFormat.of().formatHex(InetAddress.getByName(literal).getAddress());
                } catch (UnknownHostException ignored) {
                    // Unusable peer addresses share the unknown-source budget.
                }
            }
        }
        try {
            Mac hmac = Mac.getInstance("HmacSHA256");
            hmac.init(key);
            return HexFormat.of().formatHex(hmac.doFinal((PREFIX + "source:" + canonical)
                    .getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException ex) {
            throw unavailable();
        }
    }

    private static AppException unavailable() {
        return new AppException(ErrorCode.SECURITY_ENFORCEMENT_UNAVAILABLE);
    }
}
