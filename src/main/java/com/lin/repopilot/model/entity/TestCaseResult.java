package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class TestCaseResult {
    private Long id;
    private Long summaryId;
    private Long patchValidationId;
    private String suiteName;
    private String classname;
    private String testName;
    private String caseKeyHash;
    private String status;
    private Long durationMs;
    private String failureMessage;
    private String failureDetail;
    private String compareTag;
    private LocalDateTime createdAt;
}
