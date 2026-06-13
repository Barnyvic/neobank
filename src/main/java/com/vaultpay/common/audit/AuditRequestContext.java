package com.vaultpay.common.audit;

import com.vaultpay.auth.security.UserPrincipal;
import com.vaultpay.common.ratelimit.ClientIdentityResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Optional;

@Component
public class AuditRequestContext {

    private final ClientIdentityResolver clientIdentityResolver;

    public AuditRequestContext(ClientIdentityResolver clientIdentityResolver) {
        this.clientIdentityResolver = clientIdentityResolver;
    }

    public Optional<Long> currentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal principal) {
            return Optional.of(principal.getUser().getId());
        }
        return Optional.empty();
    }

    public Optional<String> currentClientIp() {
        return currentRequest().map(clientIdentityResolver::resolveClientIp);
    }

    public Optional<HttpServletRequest> currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return Optional.of(attributes.getRequest());
        }
        return Optional.empty();
    }
}
