package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class BusinessModule {
    private Long id;
    private Long repositoryId;
    private String name;
    private String summary;
    private String description;
    private String owner;
    private String createdBy;
    private String updatedBy;
    private Integer lockVersion;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
