package com.vaultpay.common.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultpay.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuditServiceImpl implements AuditService {

    private final AuditLogRepository auditLogRepository;
    private final AuditRequestContext auditRequestContext;
    private final ObjectMapper objectMapper;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(
            String entityType,
            Long entityId,
            String action,
            Long performedBy,
            String oldValue,
            String newValue) {
        AuditLog auditLog = AuditLog.builder()
                .entityType(entityType)
                .entityId(entityId != null ? entityId : 0L)
                .action(action)
                .performedBy(performedBy)
                .oldValue(oldValue)
                .newValue(newValue)
                .ipAddress(auditRequestContext.currentClientIp().orElse(null))
                .build();
        auditLogRepository.save(auditLog);
        log.debug("Audit persisted: type={}, id={}, action={}", entityType, entityId, action);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String entityType, Long entityId, String action, Long performedBy, Map<String, ?> details) {
        record(entityType, entityId, action, performedBy, null, toJson(details));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordHttpAccess(String method, String path, int status, Long performedBy, String ipAddress) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("method", method);
        details.put("path", path);
        details.put("status", status);

        AuditLog auditLog = AuditLog.builder()
                .entityType(AuditEntityType.HTTP)
                .entityId(performedBy != null ? performedBy : 0L)
                .action(AuditAction.HTTP_REQUEST)
                .performedBy(performedBy)
                .newValue(toJson(details))
                .ipAddress(ipAddress)
                .build();
        auditLogRepository.save(auditLog);
    }

    private String toJson(Map<String, ?> details) {
        if (details == null || details.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(details);
        } catch (JsonProcessingException e) {
            throw new BusinessException("Failed to serialize audit details", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }
}
