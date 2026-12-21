package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class RepositorySnapshot {
    private Long id;
    private Long repositoryId;
    private String commitSha;
    private String branch;
    private String workspacePath;
    private Integer fileCount;
    private Long totalBytes;
    private LocalDateTime createdAt;
}
