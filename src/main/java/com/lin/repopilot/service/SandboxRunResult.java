package com.lin.repopilot.service;

/**
 * Raw outcome of one Docker sandbox invocation. {@code started} is false when the host could not
 * launch the docker CLI at all; {@code timedOut} is true when the host hard timeout killed the
 * container. {@code rawOutput} is the combined stdout/stderr without the Surefire transport frame
 * (bounded in memory, not yet sanitized); {@code surefireFrame} is the extracted Surefire frame body
 * when the script emitted one, otherwise null.
 */
public record SandboxRunResult(
        boolean started,
        boolean timedOut,
        Integer exitCode,
        String errorCode,
        String errorMessage,
        String rawOutput,
        String surefireFrame) {

    /** Backward-compatible 6-argument constructor used by existing callers and tests. */
    public SandboxRunResult(boolean started, boolean timedOut, Integer exitCode, String errorCode,
                            String errorMessage, String rawOutput) {
        this(started, timedOut, exitCode, errorCode, errorMessage, rawOutput, null);
    }

    public static SandboxRunResult notStarted(String errorCode, String errorMessage) {
        return new SandboxRunResult(false, false, null, errorCode, errorMessage, "", null);
    }
}
