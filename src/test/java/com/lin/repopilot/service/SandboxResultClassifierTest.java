package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class SandboxResultClassifierTest {

    private static SandboxRunResult result(boolean started, boolean timedOut, Integer exit, String code,
                                           String message, String output) {
        return new SandboxRunResult(started, timedOut, exit, code, message, output);
    }

    @Test
    void mapsScriptExitCodesToTerminalStatuses() {
        assertClassified("PASSED", null, SandboxResultClassifier.classify(result(true, false, 0, null, null, "ok")));
        assertClassified("APPLY_FAILED", null,
                SandboxResultClassifier.classify(result(true, false, 10, null, null, "patch failed")));
        assertClassified("COMPILE_FAILED", null,
                SandboxResultClassifier.classify(result(true, false, 12, null, null, "COMPILATION ERROR")));
        assertClassified("TEST_FAILED", null,
                SandboxResultClassifier.classify(result(true, false, 14, null, null, "Tests run: 1, Failures: 1")));
        assertClassified("TIMEOUT", null,
                SandboxResultClassifier.classify(result(true, false, 11, null, null, "")));
        assertClassified("TIMEOUT", null,
                SandboxResultClassifier.classify(result(true, false, 13, null, null, "")));
        assertClassified("TIMEOUT", null,
                SandboxResultClassifier.classify(result(true, false, 15, null, null, "")));
    }

    @Test
    void recognisesOfflineDependencyFailureFromCompileOrTestLog() {
        assertClassified("DEPENDENCY_UNAVAILABLE", null, SandboxResultClassifier.classify(result(true, false, 12,
                null, null, "[ERROR] Failed to execute goal ... Could not resolve dependencies for project x")));
        assertClassified("DEPENDENCY_UNAVAILABLE", null, SandboxResultClassifier.classify(result(true, false, 12,
                null, null, "[ERROR] Cannot access central (https://repo.maven.apache.org) in offline mode")));
        assertClassified("DEPENDENCY_UNAVAILABLE", null, SandboxResultClassifier.classify(result(true, false, 14,
                null, null, "Non-resolvable parent POM for fixture:demo")));
        assertClassified("COMPILE_FAILED", null,
                SandboxResultClassifier.classify(result(true, false, 12, null, null, "Some other compile error")));
        assertClassified("TEST_FAILED", null,
                SandboxResultClassifier.classify(result(true, false, 14, null, null, "AssertionFailedError")));
    }

    @Test
    void mapsHardTimeoutAndDockerFailures() {
        assertClassified("TIMEOUT", null, SandboxResultClassifier.classify(result(true, true, null, null, null, "")));
        assertClassified("FAILED", "SANDBOX_UNAVAILABLE",
                SandboxResultClassifier.classify(result(false, false, null, "SANDBOX_UNAVAILABLE",
                        "Docker 不可用", "")));
        assertClassified("FAILED", "SANDBOX_UNAVAILABLE",
                SandboxResultClassifier.classify(result(true, false, 1, null, null,
                        "Cannot connect to the Docker daemon at npipe:////./pipe/x")));
        assertClassified("FAILED", "SANDBOX_ERROR",
                SandboxResultClassifier.classify(result(true, false, 30, null, null, "cp failed")));
        assertClassified("FAILED", "SANDBOX_ERROR",
                SandboxResultClassifier.classify(result(true, false, 125, null, null, "docker: mount failed")));
    }

    private static void assertClassified(String status, String errorCode,
                                         SandboxResultClassifier.Classified classified) {
        assertEquals(status, classified.status());
        if (errorCode == null) {
            assertNull(classified.errorCode());
        } else {
            assertEquals(errorCode, classified.errorCode());
        }
    }
}
