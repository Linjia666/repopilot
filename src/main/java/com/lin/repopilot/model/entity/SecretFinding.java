package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class SecretFinding {
    private Long id;
    private Long indexJobId;
    private String path;
    private Integer lineNo;
    private String findingType;
    private String maskedSnippet;
    private LocalDateTime createdAt;
}
