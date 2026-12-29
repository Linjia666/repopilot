package com.lin.repopilot.model.dto;

import java.util.List;

public record IngestRuntimeLogRequest(String serviceName, List<RuntimeLogInput> entries) {
}
