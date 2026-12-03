package com.vaultpay.common.ratelimit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("RateLimitKeyResolver")
class RateLimitKeyResolverTest {

    private final RateLimitKeyResolver resolver = new RateLimitKeyResolver();

    private Optional<RateLimitKeyResolver.Group> group(String method, String path) {
        return resolver.resolveGroup(new MockHttpServletRequest(method, path));
    }

    @Test
    @DisplayName("the signed Paystack webhook is not throttled per IP")
    void webhookIsExempt() {
        assertThat(group("POST", "/api/v1/paystack/webhook")).isEmpty();
    }

    @Test
    @DisplayName("login keeps its strict group; other auth routes are public; money routes need a user")
    void otherRoutesKeepTheirGroups() {
        assertThat(group("POST", "/api/v1/auth/login")).contains(RateLimitKeyResolver.Group.LOGIN);
        assertThat(group("POST", "/api/v1/auth/register")).contains(RateLimitKeyResolver.Group.PUBLIC);
        assertThat(group("POST", "/api/v1/auth/refresh")).contains(RateLimitKeyResolver.Group.PUBLIC);
        assertThat(group("POST", "/api/v1/transactions/transfer")).contains(RateLimitKeyResolver.Group.AUTHENTICATED);
        assertThat(group("GET", "/api/v1/wallets")).contains(RateLimitKeyResolver.Group.AUTHENTICATED);
    }

    @Test
    @DisplayName("docs and non-API paths are not rate limited")
    void docsAreExempt() {
        assertThat(group("GET", "/swagger-ui/index.html")).isEmpty();
        assertThat(group("GET", "/api-docs")).isEmpty();
        assertThat(group("GET", "/actuator/health")).isEmpty();
        assertThat(group("GET", "/favicon.ico")).isEmpty();
    }
}
