package com.lin.repopilot.common;

public enum ErrorCode {
    INVALID_URL(400),
    INVALID_PARAMETER(400),
    PATH_FORBIDDEN(400),
    PATCH_NO_ELIGIBLE_FILES(400),
    NOT_PUBLIC(403),
    NOT_FOUND(404),
    PATCH_NOT_FOUND(404),
    PATCH_VALIDATION_NOT_FOUND(404),
    CLONE_IN_PROGRESS(409),
    INDEX_IN_PROGRESS(409),
    INDEX_NOT_READY(409),
    INVESTIGATION_IN_PROGRESS(409),
    PATCH_NOT_ALLOWED(409),
    PATCH_NOT_READY(409),
    REPO_TOO_LARGE(413),
    CLONE_FAILED(500),
    INDEX_FAILED(500),
    INVESTIGATION_FAILED(500),
    LLM_NOT_CONFIGURED(500),
    LLM_ERROR(500),
    REPORT_INVALID(500),
    BUDGET_EXCEEDED(500),
    INTERNAL_ERROR(500),
    GITHUB_API_ERROR(502),
    SANDBOX_UNAVAILABLE(503),
    CLONE_TIMEOUT(504);

    private final int httpStatus;

    ErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    public int httpStatus() {
        return httpStatus;
    }
}
