package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * One source/reference object attached to a knowledge entry (investigation task, patch suggestion,
 * validation, review, delivery, G1 comment or test quality summary). Rows are written once in the
 * same transaction as the knowledge entry and only cascade from knowledge_entry itself; old-table
 * ids are stored as plain columns so cleaning old validation data can never delete published knowledge.
 */
@Data
public class KnowledgeRef {
    private Long id;
    private Long knowledgeId;
    private String refType;
    private Long refId;
    private String refLabel;
    private Integer sortOrder;
    private LocalDateTime createdAt;
}
