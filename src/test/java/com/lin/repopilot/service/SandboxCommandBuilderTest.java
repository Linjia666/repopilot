package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class SandboxCommandBuilderTest {

    private static SandboxRunRequest request() {
        return new SandboxRunRequest(12L, Path.of("workspace/snapshots/fixture"), "--- a/x\n+++ b/x\n",
                "docker", "repopilot-sandbox-maven:17", Path.of("C:/Users/demo/.m2/repository"),
                1024, 1, 128, 64, 256, 20, 120, 180, 360, 12000);
    }

    @Test
    void buildsIsolatedReadOnlyNetworklessDockerCommand() {
        List<String> cmd = SandboxCommandBuilder.dockerRunCommand(request(), "repopilot-sbx-test");
        String joined = String.join(" ", cmd);
        assertEquals("docker", cmd.get(0));
        assertEquals("run", cmd.get(1));
        assertTrue(joined.contains("--rm"));
        assertTrue(joined.contains("-i"));
        assertTrue(joined.contains("--name repopilot-sbx-test"));
        assertTrue(joined.contains("--network none"));
        assertTrue(joined.contains("--read-only"));
        assertTrue(joined.contains("--cap-drop ALL"));
        assertTrue(joined.contains("--security-opt no-new-privileges"));
        assertTrue(joined.contains("--user 1000:1000"));
        assertTrue(joined.contains("--memory 1024m --memory-swap 1024m"));
        assertTrue(joined.contains("--cpus 1"));
        assertTrue(joined.contains("--pids-limit 128"));
        assertTrue(joined.contains("--tmpfs /tmp:rw,mode=1777,size=64m"));
        assertTrue(joined.contains("--tmpfs /work:rw,mode=1777,size=256m"));
        assertTrue(joined.contains("--env HOME=/tmp"));
        assertTrue(joined.contains("--env MAVEN_CONFIG=/tmp/.m2"));
        assertTrue(joined.contains(",target=/src,readonly"));
        assertTrue(joined.contains(",target=/m2,readonly"));
        assertTrue(joined.contains("repopilot-sandbox-maven:17"));
        assertTrue(cmd.contains("sh"));
        assertTrue(cmd.contains("-c"));
        // host secret env names or host values are never passed as container args
        assertFalse(joined.contains("MYSQL_ROOT_PASSWORD"));
        assertFalse(joined.contains("BIGMODEL_API_KEY"));
        assertFalse(joined.contains("GITHUB_TOKEN"));
        assertFalse(joined.contains("--network host"));
        assertEquals("repopilot-sandbox-maven:17", cmd.get(cmd.size() - 4));
    }

    @Test
    void scriptRunsApplyCompileAndTestOfflineWithTimeouts() {
        String script = SandboxCommandBuilder.script(request());
        assertTrue(script.contains("cp -R /src/. /work/"));
        assertTrue(script.contains("find /work -mindepth 1 -exec chmod u+w {} +"));
        assertTrue(script.contains("git config --global --add safe.directory /work"));
        assertTrue(script.contains("git config --global core.autocrlf true"));
        assertTrue(script.contains("timeout -k 5 20 git apply --check /tmp/patch.diff"));
        assertTrue(script.contains("timeout -k 5 20 git apply --whitespace=nowarn /tmp/patch.diff"));
        assertTrue(script.contains("timeout -k 5 120 mvn -o -B -ntp -Dmaven.repo.local=/m2 "
                + "-Duser.home=/tmp -Daether.syncContext.named.factory=noop "
                + "-Daether.enhancedLocalRepository.trackingFilename=_repopilot_untracked compile"));
        assertTrue(script.contains("timeout -k 5 180 mvn -o -B -ntp -Dmaven.repo.local=/m2 "
                + "-Duser.home=/tmp -Daether.syncContext.named.factory=noop "
                + "-Daether.enhancedLocalRepository.trackingFilename=_repopilot_untracked test"));
        assertTrue(script.contains("exit 10"));
        assertTrue(script.contains("exit 11"));
        assertTrue(script.contains("exit 12"));
        assertTrue(script.contains("exit 13"));
        assertTrue(script.contains("exit 14"));
        assertTrue(script.contains("exit 15"));
        assertTrue(script.endsWith("exit 0\n"));
        assertFalse(script.contains("mvnw"));
        assertFalse(script.contains("http://"));
        assertFalse(script.contains("https://"));
    }

    @Test
    void convertsWindowsPathsAndRejectsCommaInMountPath() {
        Path fixture = Path.of("C:/Users/demo/.m2/repository").toAbsolutePath().normalize();
        assertEquals(fixture.toString().replace('\\', '/'), SandboxCommandBuilder.dockerPath(fixture));
        SandboxRunRequest bad = new SandboxRunRequest(1L, Path.of("C:/a,b"), "x", "docker", "img:17",
                Path.of("C:/Users/demo/.m2/repository"), 1024, 1, 128, 64, 256, 20, 120, 180, 360, 12000);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> SandboxCommandBuilder.dockerRunCommand(bad, "repopilot-sbx-x"));
    }

    @Test
    void scriptEmitsBoundedSurefireFrameOnlyAroundTestOutcomeAndKeepsExitCodes() {
        String script = SandboxCommandBuilder.script(request());
        assertTrue(script.contains("emit_surefire()"));
        assertTrue(script.contains("target/surefire-reports"));
        assertTrue(script.contains("-gt 200"));
        assertTrue(script.contains("-gt 131072"));
        assertTrue(script.contains("__RP_SUREFIRE_V1_BEGIN__"));
        assertTrue(script.contains("__RP_SUREFIRE_V1_END__"));
        // Called exactly three times: timeout(13), test failure(14), and normal exit(0).
        assertEquals(2, script.split("emit_surefire; exit", -1).length - 1);
        assertTrue(script.contains("\nemit_surefire\nexit 0\n"));
        assertTrue(script.endsWith("exit 0\n"));
        // Apply and compile failure branches must still exit directly without reporting stale tests.
        assertTrue(script.contains("if [ $ec -ne 0 ]; then exit 12; fi\n"));
        assertFalse(script.contains("exit 12; emit_surefire"));
        assertFalse(script.contains("http://"));
        assertFalse(script.contains("https://"));
    }

    @Test
    void scriptKeepsNetworklessOfflineReadOnlyIsolation() {
        String script = SandboxCommandBuilder.script(request());
        assertFalse(script.contains("curl"));
        assertFalse(script.contains("wget"));
        assertFalse(script.contains("mvn install"));
        assertFalse(script.contains("dependency:get"));
    }
}
