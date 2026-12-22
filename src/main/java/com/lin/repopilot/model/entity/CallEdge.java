package com.lin.repopilot.model.entity;

import lombok.Data;

@Data
public class CallEdge {
    private Long id;
    private Long indexJobId;
    private Long callerSymbolId;
    private Long calleeSymbolId;
    private String calleeName;
    private String calleeSignature;
    private String calleeQualifiedName;
    private Long callFileId;
    private Integer callLine;
    private String resolutionStatus;
}
