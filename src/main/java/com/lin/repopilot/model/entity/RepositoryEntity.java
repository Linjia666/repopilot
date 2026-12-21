package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class RepositoryEntity {
    private Long id;
    private String owner;
    private String name;
    private String fullName;
    private String htmlUrl;
    private String defaultBranch;
    private Long sizeKb;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
