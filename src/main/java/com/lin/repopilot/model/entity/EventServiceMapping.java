package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

/** Manual service-name -> repository/baseline-snapshot mapping for automatic ticket creation. */
@Data
public class EventServiceMapping {
    private Long id;
    private String serviceName;
    private Long repositoryId;
    private Long snapshotId;
    private Boolean enabled;
    private String createdBy;
    private String updatedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
