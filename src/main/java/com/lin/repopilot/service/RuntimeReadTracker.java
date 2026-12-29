package com.lin.repopilot.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Tracks runtime evidence source ids actually returned by the read-only tools during one
 * investigation task. A report citation must be present here and still exist in the evidence store
 * before it can be accepted.
 */
public class RuntimeReadTracker {

    private final Set<String> logIds = new LinkedHashSet<>();
    private final Set<String> recordIds = new LinkedHashSet<>();
    private final ObjectMapper objectMapper;

    public RuntimeReadTracker(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void recordFromResultText(String toolName, String resultText) {
        if (resultText == null || resultText.isBlank()) {
            return;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(resultText);
        } catch (Exception e) {
            return;
        }
        if (root == null || !root.isObject() || !root.path("items").isArray()) {
            return;
        }
        for (JsonNode item : root.path("items")) {
            if (!item.isObject()) {
                continue;
            }
            if (InvestigationToolbox.QUERY_LOGS_BY_TRACE.equals(toolName) && item.hasNonNull("logId")) {
                logIds.add(item.get("logId").asText());
            } else if (InvestigationToolbox.QUERY_BUSINESS_RECORD.equals(toolName) && item.hasNonNull("id")) {
                recordIds.add(item.get("id").asText());
            }
        }
    }

    public boolean coversLog(String logId) {
        return logId != null && logIds.contains(logId);
    }

    public boolean coversRecord(String recordId) {
        return recordId != null && recordIds.contains(recordId);
    }

    public int size() {
        return logIds.size() + recordIds.size();
    }
}
