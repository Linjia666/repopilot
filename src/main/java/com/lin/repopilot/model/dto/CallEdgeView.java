package com.lin.repopilot.model.dto;

import lombok.Data;

@Data
public class CallEdgeView {
    private Long id;
    private Long callerSymbolId;
    private String callerKind;
    private String callerName;
    private String callerQualifiedName;
    private String callerSignature;
    private String callerFilePath;
    private Integer callerStartLine;
    private Long calleeSymbolId;
    private String calleeKind;
    private String calleeName;
    private String calleeSignature;
    private String calleeQualifiedName;
    private String calleeFilePath;
    private Integer calleeStartLine;
    private String callFilePath;
    private Integer callLine;
    private String resolutionStatus;
}
