package com.lin.repopilot.model.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Data;

@Data
public class TestQualitySummary {
    private Long id;
    private Long patchValidationId;
    private String reportStatus;
    private String reasonCode;
    private String reason;
    private String parseNote;
    private String testVerdict;
    private String validationStatus;
    private Integer totalCount;
    private Integer passedCount;
    private Integer failedCount;
    private Integer errorCount;
    private Integer skippedCount;
    private Long caseDurationMs;
    private Integer reportFileCount;
    private Boolean casesTruncated;
    private String coverageStatus;
    private BigDecimal lineCoveragePct;
    private BigDecimal branchCoveragePct;
    private Long baselineValidationId;
    private String baselineReportStatus;
    private String compareStatus;
    private String compareNote;
    private Integer newFailureCount;
    private Integer fixedFailureCount;
    private Integer unchangedFailureCount;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
