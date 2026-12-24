package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class SecretScan {
    private Long id;
    private Long indexJobId;
    private Integer filesScanned;
    private Integer filesSkippedSensitive;
    private Integer findingCount;
    private Boolean truncated;
    private LocalDateTime createdAt;
}
