package com.lin.repopilot.service;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pure mapping from the fixed sandbox script exit codes to stored validation statuses. The script
 * itself reports distinct exit codes for apply/compile/test failures and timeouts; offline Maven
 * dependency failures are recognised from the captured log because the script cannot know them.
 */
public final class SandboxResultClassifier {

    public static final String PASSED = "PASSED";
    public static final String APPLY_FAILED = "APPLY_FAILED";
    public static final String COMPILE_FAILED = "COMPILE_FAILED";
    public static final String TEST_FAILED = "TEST_FAILED";
    public static final String DEPENDENCY_UNAVAILABLE = "DEPENDENCY_UNAVAILABLE";
    public static final String TIMEOUT = "TIMEOUT";
    public static final String FAILED = "FAILED";

    public static final String ERR_UNAVAILABLE = "SANDBOX_UNAVAILABLE";
    public static final String ERR_ERROR = "SANDBOX_ERROR";

    private static final Pattern DEPENDENCY_PATTERN = Pattern.compile(
            "could not resolve dependencies|cannot access .* in offline mode|has not been downloaded from it before|"
                    + "non-resolvable parent pom|the following artifacts could not be resolved|"
                    + "could not transfer artifact|cannot access central .* in offline mode|"
                    + "failed to read artifact descriptor",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern DOCKER_UNAVAILABLE_PATTERN = Pattern.compile(
            "cannot connect to the docker daemon|failed to connect to the docker api|"
                    + "is the docker daemon running|error during connect|docker daemon",
            Pattern.CASE_INSENSITIVE);

    private SandboxResultClassifier() {
    }

    public record Classified(String status, String errorCode, String errorMessage) {
    }

    public static Classified classify(SandboxRunResult raw) {
        if (raw == null || !raw.started()) {
            String code = raw == null || raw.errorCode() == null ? ERR_ERROR : raw.errorCode();
            String message = raw == null || raw.errorMessage() == null || raw.errorMessage().isBlank()
                    ? "沙箱容器启动失败" : raw.errorMessage();
            return new Classified(FAILED, code, message);
        }
        if (raw.timedOut()) {
            return new Classified(TIMEOUT, null, "沙箱验证超过硬超时，已强制终止容器");
        }
        int code = raw.exitCode() == null ? -1 : raw.exitCode();
        return switch (code) {
            case 0 -> new Classified(PASSED, null, null);
            case 10 -> new Classified(APPLY_FAILED, null, "git apply 应用 diff 失败（退出码 10）");
            case 11 -> new Classified(TIMEOUT, null, "编译超时，已终止");
            case 12 -> depsUnavailable(raw.rawOutput())
                    ? new Classified(DEPENDENCY_UNAVAILABLE, null, "离线 Maven 仓库缺少编译依赖，未联网下载")
                    : new Classified(COMPILE_FAILED, null, "mvn -o compile 失败（退出码 12）");
            case 13 -> new Classified(TIMEOUT, null, "测试超时，已终止");
            case 14 -> depsUnavailable(raw.rawOutput())
                    ? new Classified(DEPENDENCY_UNAVAILABLE, null, "离线 Maven 仓库缺少测试依赖，未联网下载")
                    : new Classified(TEST_FAILED, null, "mvn -o test 失败（退出码 14）");
            case 15 -> new Classified(TIMEOUT, null, "git apply 超时，已终止");
            case 30 -> new Classified(FAILED, ERR_ERROR, "沙箱准备阶段失败（复制工作区或写入 diff 失败）");
            default -> dockerLooksUnavailable(raw.rawOutput())
                    ? new Classified(FAILED, ERR_UNAVAILABLE, "Docker 不可用，沙箱容器无法启动")
                    : new Classified(FAILED, ERR_ERROR, "沙箱容器异常退出（退出码 " + code + "）");
        };
    }

    static boolean depsUnavailable(String output) {
        return output != null && DEPENDENCY_PATTERN.matcher(output).find();
    }

    static boolean dockerLooksUnavailable(String output) {
        return output != null && DOCKER_UNAVAILABLE_PATTERN.matcher(output.toLowerCase(Locale.ROOT)).find();
    }
}
