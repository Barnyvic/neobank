package com.vaultpay.common.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultpay.common.config.AppConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuditService")
class AuditServiceTest {

    @Mock
    private AuditLogRepository auditLogRepository;

    @Mock
    private AuditRequestContext auditRequestContext;

    private AuditService auditService;

    @BeforeEach
    void setUp() {
        auditService = new AuditServiceImpl(auditLogRepository, auditRequestContext, new AppConfig().objectMapper());
    }

    @Test
    @DisplayName("should persist business audit entries to the database")
    void shouldPersistBusinessAuditEntry() {
        when(auditRequestContext.currentClientIp()).thenReturn(Optional.of("127.0.0.1"));

        auditService.record(
                AuditEntityType.TRANSACTION,
                99L,
                AuditAction.TRANSFER,
                1L,
                Map.of("reference", "TRF-123"));

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());

        AuditLog saved = captor.getValue();
        assertThat(saved.getEntityType()).isEqualTo(AuditEntityType.TRANSACTION);
        assertThat(saved.getEntityId()).isEqualTo(99L);
        assertThat(saved.getAction()).isEqualTo(AuditAction.TRANSFER);
        assertThat(saved.getPerformedBy()).isEqualTo(1L);
        assertThat(saved.getIpAddress()).isEqualTo("127.0.0.1");
        assertThat(saved.getNewValue()).contains("TRF-123");
    }

    @Test
    @DisplayName("should persist HTTP access audit entries")
    void shouldPersistHttpAuditEntry() {
        auditService.recordHttpAccess("POST", "/api/v1/transactions/transfer", 200, 1L, "10.0.0.1");

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());

        AuditLog saved = captor.getValue();
        assertThat(saved.getEntityType()).isEqualTo(AuditEntityType.HTTP);
        assertThat(saved.getAction()).isEqualTo(AuditAction.HTTP_REQUEST);
        assertThat(saved.getNewValue()).contains("/api/v1/transactions/transfer");
    }
}
