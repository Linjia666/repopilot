package com.lin.repopilot.model.dto;

import java.util.List;

public record IngestRuntimeRecordRequest(String serviceName, List<RuntimeBusinessRecordInput> records) {
}
