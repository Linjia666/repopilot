package com.lin.repopilot.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.mapper.TicketAuditMapper;
import com.lin.repopilot.model.dto.TicketAuditView;
import com.lin.repopilot.model.entity.TicketAudit;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Single write entry for the append-only ticket audit log. The mapper exposes INSERT/SELECT only;
 * audit rows are written inside the same transaction as the state change they describe.
 */
@Component
public class TicketAuditService {

    private final TicketAuditMapper auditMapper;
    private final ObjectMapper objectMapper;

    public TicketAuditService(TicketAuditMapper auditMapper, ObjectMapper objectMapper) {
        this.auditMapper = auditMapper;
        this.objectMapper = objectMapper;
    }

    public void record(Long ticketId, String entityType, Long entityId, String action,
                       String fromState, String toState, String actorType, String actor,
                       Map<String, Object> detail) {
        TicketAudit audit = new TicketAudit();
        audit.setTicketId(ticketId);
        audit.setEntityType(entityType);
        audit.setEntityId(entityId);
        audit.setAction(action);
        audit.setFromState(fromState);
        audit.setToState(toState);
        audit.setActorType(actorType);
        audit.setActor(actor);
        if (detail != null && !detail.isEmpty()) {
            try {
                audit.setDetailJson(objectMapper.writeValueAsString(detail));
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("审计详情序列化失败", e);
            }
        }
        auditMapper.insert(audit);
    }

    public List<TicketAuditView> list(Long ticketId, int limit) {
        return auditMapper.findByTicketId(ticketId, limit).stream()
                .map(a -> new TicketAuditView(a.getId(), a.getTicketId(), a.getEntityType(), a.getEntityId(),
                        a.getAction(), a.getFromState(), a.getToState(), a.getActorType(), a.getActor(),
                        a.getDetailJson(), a.getCreatedAt()))
                .toList();
    }
}
