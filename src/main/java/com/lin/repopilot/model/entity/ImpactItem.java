package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class ImpactItem {
    private Long id;
    private Long analysisId;
    private String itemStatus;
    private String category;
    private String title;
    private String detail;
    private String evidenceFile;
    private Integer evidenceStartLine;
    private Integer evidenceEndLine;
    private Long evidenceIndexJobId;
    private String evidenceRef;
    private Long relatedModuleId;
    private String relatedModuleName;
    private Long relatedAssetId;
    private String relatedAssetName;
    private String confirmedBy;
    private LocalDateTime confirmedAt;
    private LocalDateTime createdAt;
}
