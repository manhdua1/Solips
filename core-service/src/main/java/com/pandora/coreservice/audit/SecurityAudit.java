package com.pandora.coreservice.audit;

import com.pandora.coreservice.exception.AppException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

@Component
public class SecurityAudit {
    private static final Logger LOG = LoggerFactory.getLogger("solips.security.audit");
    public static final String CORRELATION_HEADER = "X-Correlation-ID";
    private static final String CORRELATION = SecurityAudit.class.getName() + ".correlation";

    public enum Action {
        LOGIN, FACE_ENROLL, FACE_DELETE, FACE_QUALITY, FACE_DEMO, FACE_SCAN, ACCOUNT_CREATE, ACCOUNT_UPDATE,
        ACCOUNT_PASSWORD_RESET, ACCOUNT_EMPLOYEE_LINK, DEVICE_CREATE, DEVICE_RENAME, DEVICE_REVOKE,
        ACCOUNT_ADMIN_ACCESS, DEVICE_ADMIN_ACCESS, FACE_ACCESS
    }

    public enum Outcome {
        SUCCESS, NO_CHANGE, DENIED, INVALID_CREDENTIALS, LOCKED, LOCK_CREATED, RATE_LIMITED, UNAVAILABLE, FAILED
    }

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional(propagation = Propagation.MANDATORY)
    public void committedMutation(Action action, UUID actor, UUID target, Outcome outcome) {
        entityManager.persist(new SecurityAuditEvent(action, actor, target, correlation(), outcome));
    }

    public static <T> T attempt(Action action, UUID actor, UUID target, Supplier<T> operation) {
        try {
            return operation.get();
        } catch (RuntimeException ex) {
            record(action, actor, target, failure(ex));
            throw ex;
        }
    }

    public static <T> T face(Action action, UUID actor, UUID target, Supplier<T> operation) {
        T result = attempt(action, actor, target, operation);
        record(action, actor, target, Outcome.SUCCESS);
        return result;
    }

    public static void record(Action action, UUID actor, UUID target, Outcome outcome) {
        record(action, actor, target, outcome, correlation());
    }

    private static void record(Action action, UUID actor, UUID target, Outcome outcome, UUID correlation) {
        LOG.info("{\"timestamp\":\"{}\",\"action\":\"{}\",\"actorId\":{},\"targetId\":{},\"correlationId\":\"{}\",\"outcome\":\"{}\"}",
                Instant.now(), action, nullableId(actor), nullableId(target), correlation, outcome);
    }

    public static void accessDenied(HttpServletRequest request) {
        if ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod())
                || "OPTIONS".equals(request.getMethod())) return;
        String path = path(request);
        Action action;
        if (path.equals("/api/auth/login")) {
            action = Action.LOGIN;
        } else if (path.equals("/api/admin/users") || path.startsWith("/api/admin/users/")) {
            action = Action.ACCOUNT_ADMIN_ACCESS;
        } else if (path.equals("/api/admin/devices") || path.startsWith("/api/admin/devices/")) {
            action = Action.DEVICE_ADMIN_ACCESS;
        } else if (path.matches("/api/employees/[^/]+/face(?:/quality)?")) {
            action = Action.FACE_ACCESS;
        } else {
            return;
        }
        var parts = path.split("/");
        record(action, currentActor(), parts.length > 4 && action != Action.FACE_ACCESS ? canonicalId(parts[4])
                : parts.length > 3 && action == Action.FACE_ACCESS ? canonicalId(parts[3]) : null,
                Outcome.DENIED, correlation(request));
    }

    private static UUID currentActor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated() && authentication.getPrincipal() instanceof Jwt jwt) {
            return canonicalId(jwt.getSubject());
        }
        return null;
    }

    private static UUID canonicalId(String value) {
        if (value != null && value.length() == 36) {
            try {
                var id = UUID.fromString(value);
                if (id.toString().equalsIgnoreCase(value)) return id;
            } catch (IllegalArgumentException ignored) {
                // Untrusted identifiers are never included as text in audit records.
            }
        }
        return null;
    }

    private static String path(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        String pathInfo = request.getPathInfo();
        if (!servletPath.isEmpty() || pathInfo != null) {
            return servletPath + (pathInfo == null ? "" : pathInfo);
        }
        return request.getRequestURI().substring(request.getContextPath().length());
    }

    public static void recordForRequest(HttpServletRequest request, Action action, Outcome outcome) {
        record(action, null, null, outcome, correlation(request));
    }

    public static UUID correlation(HttpServletRequest request) {
        if (request.getAttribute(CORRELATION) instanceof UUID existing) return existing;
        UUID id = UUID.randomUUID();
        request.setAttribute(CORRELATION, id);
        return id;
    }

    private static UUID correlation() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            UUID id = correlation(attributes.getRequest());
            if (attributes.getResponse() != null && !attributes.getResponse().isCommitted()) {
                attributes.getResponse().setHeader(CORRELATION_HEADER, id.toString());
            }
            return id;
        }
        return UUID.randomUUID();
    }

    public static Outcome failure(RuntimeException ex) {
        if (ex instanceof AppException app) {
            return switch (app.getErrorCode()) {
                case SECURITY_RATE_LIMIT -> Outcome.RATE_LIMITED;
                case SECURITY_ENFORCEMENT_UNAVAILABLE -> Outcome.UNAVAILABLE;
                case INVALID_CREDENTIALS -> Outcome.INVALID_CREDENTIALS;
                case UNAUTHENTICATED, ACCESS_DENIED -> Outcome.DENIED;
                default -> Outcome.FAILED;
            };
        }
        return Outcome.FAILED;
    }

    private static String nullableId(UUID id) {
        return id == null ? "null" : "\"" + id + "\"";
    }
}
