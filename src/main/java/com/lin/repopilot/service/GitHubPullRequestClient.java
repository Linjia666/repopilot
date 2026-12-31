package com.lin.repopilot.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.config.ProxyConfig;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Write-side GitHub REST client (JDK HttpClient) used by G4. The bearer token is passed per call
 * from {@link com.lin.repopilot.config.PullRequestSettings} (process environment only) and is
 * never stored, logged or echoed in error messages. The API base is restricted to
 * https://api.github.com in production; redirects are never followed.
 */
@Component
public class GitHubPullRequestClient {

    public static final String CI_PENDING = "PENDING";
    public static final String CI_SUCCESS = "SUCCESS";
    public static final String CI_FAILURE = "FAILURE";

    private static final Set<String> FAILED_CONCLUSIONS = Set.of(
            "failure", "timed_out", "cancelled", "action_required", "startup_failure", "stale");
    private static final int MAX_SUMMARY_CHARS = 500;

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String apiBaseUrl;
    private final int readTimeoutSeconds;

    @Autowired
    public GitHubPullRequestClient(AppProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, buildClient(properties), normalizeBase(properties.getGithub().getApiBaseUrl()),
                true);
    }

    /** Package-private constructor for tests using a local in-process HTTP server. */
    GitHubPullRequestClient(AppProperties properties, ObjectMapper objectMapper, HttpClient httpClient,
                            String apiBaseUrl, boolean validateBase) {
        if (validateBase) {
            validateApiBase(apiBaseUrl);
        }
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.apiBaseUrl = apiBaseUrl;
        this.readTimeoutSeconds = properties.getGithub().getReadTimeoutSeconds();
    }

    public record CreatedPullRequest(int number, String url, String state) {
    }

    public record PullRequestStatus(String state, String headSha) {
    }

    public record CiState(String status, String summary) {
    }

    public CreatedPullRequest createPullRequest(String token, String owner, String name, String head, String base,
                                                String title, String body) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", title);
        payload.put("head", head);
        payload.put("base", base);
        payload.put("body", body);
        HttpResponse<String> response = send("POST", "/repos/" + owner + "/" + name + "/pulls", token, payload,
                "application/vnd.github+json");
        int status = response.statusCode();
        if (status != 201) {
            throw mapError("创建 PR", status);
        }
        JsonNode root = parse(response.body(), "创建 PR");
        int number = root.path("number").asInt(0);
        String url = root.path("html_url").asText("");
        if (number <= 0 || url.isBlank()) {
            throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 创建 PR 响应缺少编号或链接");
        }
        String state = normalizePrState(root.path("state").asText("open"), root.path("merged").asBoolean(false));
        return new CreatedPullRequest(number, url, state);
    }

    public PullRequestStatus fetchPullRequest(String token, String owner, String name, int number) {
        HttpResponse<String> response = send("GET", "/repos/" + owner + "/" + name + "/pulls/" + number, token,
                null, "application/vnd.github+json");
        if (response.statusCode() != 200) {
            throw mapError("查询 PR 状态", response.statusCode());
        }
        JsonNode root = parse(response.body(), "查询 PR 状态");
        String state = normalizePrState(root.path("state").asText("open"),
                root.path("merged").asBoolean(false));
        String headSha = root.path("head").path("sha").asText("");
        if (!headSha.matches("[0-9a-fA-F]{7,40}")) {
            throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 未返回 PR head commit SHA");
        }
        return new PullRequestStatus(state, headSha);
    }

    public CiState fetchCiStatus(String token, String owner, String name, String commitSha) {
        HttpResponse<String> response = send("GET",
                "/repos/" + owner + "/" + name + "/commits/" + commitSha + "/check-runs", token, null,
                "application/vnd.github+json");
        if (response.statusCode() != 200) {
            throw mapError("查询 CI 检查", response.statusCode());
        }
        JsonNode root = parse(response.body(), "查询 CI 检查");
        JsonNode runs = root.path("check_runs");
        if (runs.isArray() && runs.size() > 0) {
            return classifyCheckRuns(runs);
        }
        return fetchCombinedStatus(token, owner, name, commitSha);
    }

    public void closePullRequest(String token, String owner, String name, int number) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("state", "closed");
        HttpResponse<String> response = send("PATCH", "/repos/" + owner + "/" + name + "/pulls/" + number, token,
                payload, "application/vnd.github+json");
        if (response.statusCode() != 200) {
            throw mapError("关闭 PR", response.statusCode());
        }
    }

    private CiState fetchCombinedStatus(String token, String owner, String name, String commitSha) {
        HttpResponse<String> response = send("GET", "/repos/" + owner + "/" + name + "/commits/" + commitSha
                + "/status", token, null, "application/vnd.github+json");
        if (response.statusCode() != 200) {
            throw mapError("查询 commit status", response.statusCode());
        }
        JsonNode root = parse(response.body(), "查询 commit status");
        String state = root.path("state").asText("").toLowerCase(Locale.ROOT);
        int count = root.path("statuses").isArray() ? root.path("statuses").size() : 0;
        if (count == 0) {
            return new CiState(CI_PENDING, "尚未检测到 CI 检查");
        }
        return switch (state) {
            case "success" -> new CiState(CI_SUCCESS, "commit status 为 success（" + count + " 项）");
            case "failure", "error" -> new CiState(CI_FAILURE, "commit status 为 " + state + "（" + count + " 项）");
            default -> new CiState(CI_PENDING, "commit status 为 " + (state.isEmpty() ? "pending" : state)
                    + "（" + count + " 项）");
        };
    }

    private CiState classifyCheckRuns(JsonNode runs) {
        int total = 0;
        int pending = 0;
        int failed = 0;
        List<String> failedNames = new ArrayList<>();
        for (JsonNode run : runs) {
            total++;
            String status = run.path("status").asText("");
            String conclusion = run.path("conclusion").asText("");
            if (!"completed".equals(status)) {
                pending++;
                continue;
            }
            if (FAILED_CONCLUSIONS.contains(conclusion.toLowerCase(Locale.ROOT))) {
                failed++;
                if (failedNames.size() < 5) {
                    failedNames.add(run.path("name").asText("check"));
                }
            }
        }
        if (pending > 0) {
            return new CiState(CI_PENDING, "共 " + total + " 项检查，" + pending + " 项未完成");
        }
        if (failed > 0) {
            return new CiState(CI_FAILURE, "失败检查：" + String.join(", ", failedNames));
        }
        return new CiState(CI_SUCCESS, "全部 " + total + " 项检查通过");
    }

    private static String normalizePrState(String rawState, boolean merged) {
        if (merged) {
            return "MERGED";
        }
        if ("open".equalsIgnoreCase(rawState)) {
            return "OPEN";
        }
        return "CLOSED";
    }

    private HttpResponse<String> send(String method, String path, String token, Object body, String accept) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(apiBaseUrl + path))
                .timeout(Duration.ofSeconds(readTimeoutSeconds))
                .header("Accept", accept)
                .header("User-Agent", "RepoPilot")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("Authorization", "Bearer " + token);
        try {
            if (body != null) {
                String json = objectMapper.writeValueAsString(body);
                builder.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
            } else if ("GET".equals(method)) {
                builder.GET();
            } else {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            }
            return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 请求失败：" + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 请求被中断");
        }
    }

    private JsonNode parse(String body, String action) {
        try {
            return objectMapper.readTree(body == null ? "" : body);
        } catch (IOException e) {
            throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 响应解析失败（" + action + "）");
        }
    }

    private static BizException mapError(String action, int status) {
        if (status == 401 || status == 403) {
            return new BizException(ErrorCode.GITHUB_API_ERROR,
                    "GitHub API 认证或权限不足，无法" + action + "（HTTP " + status + "）");
        }
        if (status == 404) {
            return new BizException(ErrorCode.GITHUB_API_ERROR,
                    "GitHub API 返回 404，无法" + action + "（仓库/PR 不存在或 token 无权访问）");
        }
        if (status == 422) {
            return new BizException(ErrorCode.GITHUB_API_ERROR,
                    "GitHub API 拒绝" + action + "（HTTP 422：可能已存在同分支 PR、缺少提交或分支保护限制）");
        }
        if (status == 429) {
            return new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 触发限流，无法" + action + "（HTTP 429）");
        }
        if (status >= 300 && status < 400) {
            return new BizException(ErrorCode.GITHUB_API_ERROR,
                    "GitHub API 返回重定向（HTTP " + status + "），已拒绝跟随");
        }
        return new BizException(ErrorCode.GITHUB_API_ERROR,
                "GitHub API 返回异常状态（HTTP " + status + "），无法" + action);
    }

    private static HttpClient buildClient(AppProperties properties) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(properties.getGithub().getConnectTimeoutSeconds()));
        ProxySelector proxySelector = ProxyConfig.buildSelector(properties.getProxy());
        if (proxySelector != null) {
            builder.proxy(proxySelector);
        }
        return builder.build();
    }

    private static String normalizeBase(String base) {
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private static void validateApiBase(String baseUrl) {
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("repopilot.github.api-base-url 不是合法 URL");
        }
        boolean noExtraParts = uri.getRawUserInfo() == null && uri.getPort() == -1
                && uri.getRawQuery() == null && uri.getRawFragment() == null
                && (uri.getRawPath() == null || uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()));
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || !"api.github.com".equalsIgnoreCase(uri.getHost()) || !noExtraParts) {
            throw new IllegalStateException("repopilot.github.api-base-url 只允许 https://api.github.com");
        }
    }
}
