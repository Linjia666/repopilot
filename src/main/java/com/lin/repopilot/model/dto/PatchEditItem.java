package com.lin.repopilot.model.dto;

/**
 * One structured edit proposed by the model. {@code index} is the position in the submitted
 * edits list and is used to correlate the edit with its validation result.
 */
public record PatchEditItem(
        int index,
        String file,
        String originalSnippet,
        String replacementSnippet,
        String rationale) {
}
