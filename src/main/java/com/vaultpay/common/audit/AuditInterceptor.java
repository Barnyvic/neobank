package com.vaultpay.common.audit;

import com.vaultpay.common.ratelimit.ClientIdentityResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Set;

@Component
@RequiredArgsConstructor
public class AuditInterceptor implements HandlerInterceptor {

    private static final Set<String> MUTATING_METHODS = Set.of(
            HttpMethod.POST.name(),
            HttpMethod.PUT.name(),
            HttpMethod.PATCH.name(),
            HttpMethod.DELETE.name());

    private final AuditService auditService;
    private final AuditRequestContext auditRequestContext;
    private final ClientIdentityResolver clientIdentityResolver;

    @Override
    public void afterCompletion(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception ex) {
        if (!shouldAudit(request)) {
            return;
        }

        Long userId = auditRequestContext.currentUserId().orElse(null);
        String ip = clientIdentityResolver.resolveClientIp(request);
        auditService.recordHttpAccess(
                request.getMethod(),
                request.getRequestURI(),
                response.getStatus(),
                userId,
                ip);
    }

    private boolean shouldAudit(HttpServletRequest request) {
        if (!MUTATING_METHODS.contains(request.getMethod())) {
            return false;
        }

        String path = request.getRequestURI();
        if (!path.startsWith("/api/")) {
            return false;
        }
        if (path.startsWith("/api-docs") || path.startsWith("/swagger-ui")) {
            return false;
        }
        return !path.startsWith("/actuator");
    }
}
