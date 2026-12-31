package com.voting.votingportal.admin;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditService {
    private final AuditLogRepository auditLogs;

    public AuditService(AuditLogRepository auditLogs) {
        this.auditLogs = auditLogs;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void log(String actorType, Long actorId, String actorUsername,
                    String action, String targetType, String targetId,
                    String summary, String detailsJson) {
        AuditLog entry = new AuditLog();
        entry.setActorType(actorType);
        entry.setActorId(actorId);
        entry.setActorUsername(actorUsername);
        entry.setAction(action);
        entry.setTargetType(targetType);
        entry.setTargetId(targetId);
        entry.setSummary(summary != null && summary.length() > 500 ? summary.substring(0, 500) : summary);
        entry.setDetailsJson(detailsJson);
        auditLogs.save(entry);
    }

    public void logAdmin(AdminUser admin, String action, String targetType, String targetId, String summary) {
        log("ADMIN", admin != null ? admin.getAdminId() : null,
                admin != null ? admin.getUsername() : "unknown",
                action, targetType, targetId, summary, null);
    }
}
