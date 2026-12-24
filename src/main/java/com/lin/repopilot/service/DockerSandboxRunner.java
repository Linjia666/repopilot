package com.lin.repopilot.service;

import com.lin.repopilot.config.AppProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * Production sandbox runner: invokes the Docker CLI to run one disposable, network-less container.
 * The host never runs mvn/git against repository content. Host Maven repository and snapshot
 * workspace are mounted read-only; the container copies the snapshot to an in-memory /work tmpfs,
 * applies the diff from stdin and runs offline Maven. Containers are always removed, including on
 * timeout. Secret host environment variables are stripped from the docker CLI child process.
 */
@Component
public class DockerSandboxRunner implements SandboxRunner {

    private static final int MAX_CAPTURED_BYTES = 262_144;
    private static final int QUICK_TIMEOUT_SECONDS = 15;
    private static final int CLEANUP_TIMEOUT_SECONDS = 15;
    private static final List<String> STRIPPED_ENV = List.of(
            "MYSQL_ROOT_PASSWORD", "BIGMODEL_API_KEY", "GITHUB_TOKEN");

    @Override
    public String preflight(AppProperties.Sandbox cfg) {
        ProcessResult version = quickRun(List.of(cfg.getDockerCommand(), "version", "--format",
                "{{.Server.Version}}"));
        if (version == null || version.exitCode() != 0 || version.output().isBlank()) {
            return "Docker 不可用（无法连接 Docker daemon）";
        }
        ProcessResult image = quickRun(List.of(cfg.getDockerCommand(), "image", "inspect", cfg.getImage()));
        if (image == null || image.exitCode() != 0) {
            return "沙箱镜像不可用：" + cfg.getImage() + "（请先构建或拉取）";
        }
        Path repo = SandboxRunRequest.resolveMavenRepo(cfg);
        if (!Files.isDirectory(repo) || !Files.isReadable(repo)) {
            return "Maven 本地仓库不可用，无法离线构建";
        }
        return null;
    }

    @Override
    public SandboxRunResult run(SandboxRunRequest request) {
        String containerName = "repopilot-sbx-" + UUID.randomUUID();
        List<String> command;
        try {
            command = SandboxCommandBuilder.dockerRunCommand(request, containerName);
        } catch (RuntimeException e) {
            return SandboxRunResult.notStarted(SandboxResultClassifier.ERR_ERROR,
                    "构造沙箱命令失败：" + safeMessage(e));
        }
        Process process = null;
        BoundedOutputCollector collector = new BoundedOutputCollector(MAX_CAPTURED_BYTES);
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            for (String key : STRIPPED_ENV) {
                pb.environment().remove(key);
            }
            process = pb.start();
            final Process started = process;
            Thread reader = new Thread(() -> collector.consume(started.getInputStream()), "sandbox-reader");
            reader.setDaemon(true);
            reader.start();
            // Write the diff asynchronously so a full pipe buffer can never block the hard timeout.
            Thread writer = new Thread(() -> {
                try (OutputStream stdin = started.getOutputStream()) {
                    stdin.write(request.diffText().getBytes(StandardCharsets.UTF_8));
                    stdin.flush();
                } catch (IOException ignored) {
                    // docker may exit before reading stdin; the captured output/exit code still tell the story
                }
            }, "sandbox-stdin-writer");
            writer.setDaemon(true);
            writer.start();
            boolean finished = process.waitFor(request.hardTimeoutSeconds(), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new SandboxRunResult(true, true, null, null, null, collector.text());
            }
            int exitCode = process.exitValue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (reader.isAlive() && System.nanoTime() < deadline) {
                reader.join(100);
            }
            return new SandboxRunResult(true, false, exitCode, null, null, collector.text());
        } catch (IOException e) {
            return SandboxRunResult.notStarted(SandboxResultClassifier.ERR_ERROR,
                    "启动 docker 进程失败：" + safeMessage(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            return SandboxRunResult.notStarted(SandboxResultClassifier.ERR_ERROR, "沙箱验证被中断");
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            forceRemoveContainer(request.dockerCommand(), containerName);
        }
    }

    private void forceRemoveContainer(String dockerCommand, String containerName) {
        try {
            ProcessBuilder pb = new ProcessBuilder(dockerCommand, "rm", "-f", containerName);
            pb.redirectErrorStream(true);
            for (String key : STRIPPED_ENV) {
                pb.environment().remove(key);
            }
            Process cleanup = pb.start();
            BoundedOutputCollector collector = new BoundedOutputCollector(4096);
            InputStream in = cleanup.getInputStream();
            Thread reader = new Thread(() -> collector.consume(in), "sandbox-cleanup-reader");
            reader.setDaemon(true);
            reader.start();
            if (!cleanup.waitFor(CLEANUP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                cleanup.destroyForcibly();
            }
        } catch (Exception ignored) {
            // container is started with --rm; cleanup failure is best effort only
        }
    }

    private ProcessResult quickRun(List<String> command) {
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            for (String key : STRIPPED_ENV) {
                pb.environment().remove(key);
            }
            process = pb.start();
            BoundedOutputCollector collector = new BoundedOutputCollector(8192);
            InputStream in = process.getInputStream();
            Thread reader = new Thread(() -> collector.consume(in), "sandbox-preflight-reader");
            reader.setDaemon(true);
            reader.start();
            boolean finished = process.waitFor(QUICK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new ProcessResult(-1, "");
            }
            reader.join(1000);
            return new ProcessResult(process.exitValue(), collector.text());
        } catch (Exception e) {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            return new ProcessResult(-1, "");
        }
    }

    private String safeMessage(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getSimpleName();
        }
        String single = message.replaceAll("[\\r\\n]+", " ").trim();
        return single.length() > 200 ? single.substring(0, 200) : single;
    }

    private record ProcessResult(int exitCode, String output) {
    }

    static final class BoundedOutputCollector {
        private final int maxBytes;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        BoundedOutputCollector(int maxBytes) {
            this.maxBytes = maxBytes;
        }

        void consume(InputStream in) {
            byte[] chunk = new byte[8192];
            try (in) {
                int read;
                while ((read = in.read(chunk)) != -1) {
                    synchronized (this) {
                        int remaining = maxBytes - buffer.size();
                        if (remaining > 0) {
                            buffer.write(chunk, 0, Math.min(read, remaining));
                        }
                    }
                }
            } catch (IOException ignored) {
                // process ended or was killed
            }
        }

        synchronized String text() {
            return buffer.toString(StandardCharsets.UTF_8);
        }
    }
}
