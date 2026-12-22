package com.lin.repopilot.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.model.dto.GitHubRepoInfo;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import com.lin.repopilot.config.ProxyConfig;
import org.springframework.stereotype.Component;

@Component
public class GitHubApiClient {

    private final AppProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String apiBaseUrl;

    public GitHubApiClient(AppProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        String base = properties.getGithub().getApiBaseUrl();
        this.apiBaseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        validateApiBase(this.apiBaseUrl);
        HttpClient.Builder builder = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(properties.getGithub().getConnectTimeoutSeconds()));
        ProxySelector proxySelector = ProxyConfig.buildSelector(properties.getProxy());
        if (proxySelector != null) {
            builder.proxy(proxySelector);
        }
        this.httpClient = builder.build();
    }

    public GitHubRepoInfo fetchRepo(String owner, String name) {
        JsonNode root = get("/repos/" + owner + "/" + name);
        boolean isPrivate = root.path("private").asBoolean(false);
        if (isPrivate) {
            throw new BizException(ErrorCode.NOT_PUBLIC, "仓库为私有仓库，无法克隆");
        }
        String defaultBranch = root.path("default_branch").asText("");
        if (defaultBranch.isBlank()) {
            throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 未返回默认分支");
        }
        long sizeKb = root.path("size").asLong(0L);
        String fullName = root.path("full_name").asText(owner + "/" + name);
        String htmlUrl = root.path("html_url").asText("https://github.com/" + owner + "/" + name);
        return new GitHubRepoInfo(defaultBranch, sizeKb, fullName, htmlUrl);
    }

    public String fetchLatestCommitSha(String owner, String name, String branch) {
        String encodedBranch = URLEncoder.encode(branch, StandardCharsets.UTF_8).replace("+", "%20");
        JsonNode root = get("/repos/" + owner + "/" + name + "/commits/" + encodedBranch);
        String sha = root.path("sha").asText("");
        if (!sha.matches("[0-9a-f]{40}")) {
            throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 未返回有效的 Commit SHA");
        }
        return sha;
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

    private JsonNode get(String path) {
        AppProperties.Github github = properties.getGithub();
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(apiBaseUrl + path))
                .timeout(Duration.ofSeconds(github.getReadTimeoutSeconds()))
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "RepoPilot")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .GET();
        if (github.getToken() != null && !github.getToken().isBlank()) {
            builder.header("Authorization", "Bearer " + github.getToken().trim());
        }
        HttpResponse<String> response;
        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 请求失败：" + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 请求被中断");
        }
        int status = response.statusCode();
        if (status == 200) {
            try {
                return objectMapper.readTree(response.body());
            } catch (IOException e) {
                throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 响应解析失败");
            }
        }
        if (status == 404) {
            throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在或不可访问（未认证请求无法区分私有仓库与不存在仓库）");
        }
        if (status >= 300 && status < 400) {
            throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 返回重定向（HTTP " + status + "），已拒绝跟随");
        }
        if (status == 403 || status == 429 || status >= 500) {
            throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 暂不可用或触发限流（HTTP " + status + "）");
        }
        throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 返回异常状态（HTTP " + status + "）");
    }
}
