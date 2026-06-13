package com.vaultpay.common.audit;

import java.util.Map;

public interface AuditService {

    void record(
            String entityType,
            Long entityId,
            String action,
            Long performedBy,
            String oldValue,
            String newValue);

    void record(String entityType, Long entityId, String action, Long performedBy, Map<String, ?> details);

    void recordHttpAccess(String method, String path, int status, Long performedBy, String ipAddress);
}
