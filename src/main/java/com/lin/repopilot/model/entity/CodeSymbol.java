package com.lin.repopilot.model.entity;

import lombok.Data;

@Data
public class CodeSymbol {
    private Long id;
    private Long indexJobId;
    private Long fileId;
    private Long parentSymbolId;
    private String kind;
    private String name;
    private String qualifiedName;
    private String signature;
    private String qualifiedSignature;
    private String visibility;
    private Integer startLine;
    private Integer endLine;
}
