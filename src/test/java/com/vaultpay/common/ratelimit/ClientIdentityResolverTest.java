package com.vaultpay.common.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("ClientIdentityResolver Tests")
class ClientIdentityResolverTest {

    @Mock
    private HttpServletRequest request;

    private final ClientIdentityResolver resolver = new ClientIdentityResolver();

    @Test
    @DisplayName("should use request remote address for rate-limit keys")
    void shouldUseRemoteAddr() {
        when(request.getRemoteAddr()).thenReturn("203.0.113.50");

        assertThat(resolver.resolveClientIp(request)).isEqualTo("203.0.113.50");
    }
}
