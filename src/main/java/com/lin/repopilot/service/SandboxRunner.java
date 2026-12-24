package com.lin.repopilot.service;

import com.lin.repopilot.config.AppProperties;

/**
 * Abstraction over the Docker sandbox so tests can script every outcome without a Docker daemon.
 * The production implementation never runs mvn/git on the host; it only invokes the docker CLI.
 */
public interface SandboxRunner {

    /**
     * Verifies Docker, the configured sandbox image and the local Maven repository. Returns null
     * when usable, otherwise a short non-secret reason.
     */
    String preflight(AppProperties.Sandbox cfg);

    SandboxRunResult run(SandboxRunRequest request);
}
