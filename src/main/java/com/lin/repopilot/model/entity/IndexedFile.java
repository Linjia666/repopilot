package com.lin.repopilot.model.entity;

import lombok.Data;

@Data
public class IndexedFile {
    private Long id;
    private Long indexJobId;
    private String path;
    private String language;
    private Long sizeBytes;
    private Integer lineCount;
    private String parseStatus;
    private String parseError;
}
