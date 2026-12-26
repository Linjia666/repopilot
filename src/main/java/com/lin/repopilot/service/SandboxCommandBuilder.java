package com.lin.repopilot.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds the docker CLI argument list and the fixed in-container shell script. Everything here is
 * deterministic and unit tested: no host env is forwarded, the snapshot and Maven repository are
 * mounted read-only, networking is disabled and every Linux capability is dropped.
 */
public final class SandboxCommandBuilder {

    private SandboxCommandBuilder() {
    }

    public static List<String> dockerRunCommand(SandboxRunRequest request, String containerName) {
        if (containerName == null || containerName.isBlank()) {
            throw new IllegalArgumentException("容器名称不能为空");
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(request.dockerCommand());
        cmd.add("run");
        cmd.add("--rm");
        cmd.add("-i");
        cmd.add("--name");
        cmd.add(containerName);
        cmd.add("--label");
        cmd.add("repopilot.sandbox=true");
        cmd.add("--label");
        cmd.add("repopilot.validation=" + request.validationId());
        cmd.add("--network");
        cmd.add("none");
        cmd.add("--read-only");
        cmd.add("--cap-drop");
        cmd.add("ALL");
        cmd.add("--security-opt");
        cmd.add("no-new-privileges");
        cmd.add("--user");
        cmd.add("1000:1000");
        cmd.add("--memory");
        cmd.add(request.memoryMb() + "m");
        cmd.add("--memory-swap");
        cmd.add(request.memoryMb() + "m");
        cmd.add("--cpus");
        cmd.add(String.valueOf(request.cpus()));
        cmd.add("--pids-limit");
        cmd.add(String.valueOf(request.pidsLimit()));
        cmd.add("--tmpfs");
        cmd.add("/tmp:rw,mode=1777,size=" + request.tmpTmpfsMb() + "m");
        cmd.add("--tmpfs");
        cmd.add("/work:rw,mode=1777,size=" + request.workTmpfsMb() + "m");
        cmd.add("--env");
        cmd.add("HOME=/tmp");
        cmd.add("--env");
        cmd.add("MAVEN_CONFIG=/tmp/.m2");
        cmd.add("--env");
        cmd.add("MAVEN_OPTS=-Xmx384m -Djava.io.tmpdir=/tmp");
        cmd.add("--mount");
        cmd.add("type=bind,source=" + dockerPath(request.snapshotDir()) + ",target=/src,readonly");
        cmd.add("--mount");
        cmd.add("type=bind,source=" + dockerPath(request.mavenRepoPath()) + ",target=/m2,readonly");
        cmd.add(request.image());
        cmd.add("sh");
        cmd.add("-c");
        cmd.add(script(request));
        return cmd;
    }

    static String dockerPath(Path path) {
        String raw = path.toAbsolutePath().normalize().toString().replace('\\', '/');
        if (raw.contains(",")) {
            throw new IllegalArgumentException("沙箱挂载路径包含不支持的字符");
        }
        return raw;
    }

    static String script(SandboxRunRequest request) {
        int apply = request.applyTimeoutSeconds();
        int compile = request.compileTimeoutSeconds();
        int test = request.testTimeoutSeconds();
        return "set +e\n"
                + surefireFunction()
                + "cat > /tmp/patch.diff || exit 30\n"
                + "cp -R /src/. /work/ >/tmp/cp.log 2>&1 || { cat /tmp/cp.log; exit 30; }\n"
                + "find /work -mindepth 1 -exec chmod u+w {} + 2>/dev/null || true\n"
                + "cd /work || exit 30\n"
                + "export HOME=/tmp\n"
                + "git config --global --add safe.directory /work >/dev/null 2>&1\n"
                + "git config --global core.autocrlf true\n"
                + "timeout -k 5 " + apply + " git apply --check /tmp/patch.diff\n"
                + "ec=$?\n"
                + "if [ $ec -eq 124 ] || [ $ec -eq 137 ]; then exit 15; fi\n"
                + "if [ $ec -ne 0 ]; then exit 10; fi\n"
                + "timeout -k 5 " + apply + " git apply --whitespace=nowarn /tmp/patch.diff\n"
                + "ec=$?\n"
                + "if [ $ec -eq 124 ] || [ $ec -eq 137 ]; then exit 15; fi\n"
                + "if [ $ec -ne 0 ]; then exit 10; fi\n"
                + "timeout -k 5 " + compile + " mvn -o -B -ntp -Dmaven.repo.local=/m2 "
                + "-Duser.home=/tmp -Daether.syncContext.named.factory=noop "
                + "-Daether.enhancedLocalRepository.trackingFilename=_repopilot_untracked compile\n"
                + "ec=$?\n"
                + "if [ $ec -eq 124 ] || [ $ec -eq 137 ]; then exit 11; fi\n"
                + "if [ $ec -ne 0 ]; then exit 12; fi\n"
                + "timeout -k 5 " + test + " mvn -o -B -ntp -Dmaven.repo.local=/m2 "
                + "-Duser.home=/tmp -Daether.syncContext.named.factory=noop "
                + "-Daether.enhancedLocalRepository.trackingFilename=_repopilot_untracked test\n"
                + "ec=$?\n"
                + "if [ $ec -eq 124 ] || [ $ec -eq 137 ]; then emit_surefire; exit 13; fi\n"
                + "if [ $ec -ne 0 ]; then emit_surefire; exit 14; fi\n"
                + "emit_surefire\n"
                + "exit 0\n";
    }

    /**
     * Emits TEST-*.xml files from the container tmpfs workspace before the container is removed.
     * Bounded at 200 files, 128 KB per file and 128 KB raw total; exceeding any limit sets oversize=1
     * (never silently drops failing classes and claims PASS). Pure POSIX sh + coreutils base64/wc.
     */
    private static String surefireFunction() {
        return "emit_surefire() {\n"
                + "  d=/work/target/surefire-reports\n"
                + "  body=/tmp/surefire-body.txt\n"
                + "  : > \"$body\" || return 0\n"
                + "  n=0\n"
                + "  tot=0\n"
                + "  over=0\n"
                + "  if [ -d \"$d\" ]; then\n"
                + "    for f in \"$d\"/TEST-*.xml; do\n"
                + "      [ -f \"$f\" ] || continue\n"
                + "      sz=$(wc -c < \"$f\" | tr -d ' ')\n"
                + "      nextn=$((n + 1))\n"
                + "      nexttot=$((tot + sz))\n"
                + "      if [ \"$nextn\" -gt 200 ] || [ \"$sz\" -gt 131072 ] || [ \"$nexttot\" -gt 131072 ]; then\n"
                + "        over=1\n"
                + "        break\n"
                + "      fi\n"
                + "      b64=$(base64 < \"$f\" | tr -d '\\r\\n')\n"
                + "      if [ -z \"$b64\" ]; then\n"
                + "        over=1\n"
                + "        break\n"
                + "      fi\n"
                + "      n=$nextn\n"
                + "      tot=$nexttot\n"
                + "      printf 'F %s %s\\n' \"$sz\" \"$b64\" >> \"$body\"\n"
                + "    done\n"
                + "  fi\n"
                + "  printf '__RP_SUREFIRE_V1_BEGIN__\\n'\n"
                + "  printf 'M %s %s %s\\n' \"$n\" \"$tot\" \"$over\"\n"
                + "  cat \"$body\"\n"
                + "  printf 'E\\n__RP_SUREFIRE_V1_END__\\n'\n"
                + "  rm -f \"$body\"\n"
                + "  return 0\n"
                + "}\n";
    }
}
