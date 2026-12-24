package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class BusinessAsset {
    private Long id;
    private Long moduleId;
    private String assetType;
    private String name;
    private String identifier;
    private String detail;
    private String url;
    private String createdBy;
    private String updatedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
