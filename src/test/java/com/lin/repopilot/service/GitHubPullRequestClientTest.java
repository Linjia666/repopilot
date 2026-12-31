package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.service.GitHubPullRequestClient.CiState;
import com.lin.repopilot.service.GitHubPullRequestClient.CreatedPullRequest;
import com.lin.repopilot.service.GitHubPullRequestClient.PullRequestStatus;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GitHubPullRequestClientTest {

    private static final String TOKEN = "ghp_testtoken_1234567890";

    private HttpServer server;
    private GitHubPullRequestClient client;
    private final AtomicReference<String> lastMethod = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastAuth = new AtomicReference<>();
    private final AtomicReference<String> lastPath = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        client = new GitHubPullRequestClient(new AppProperties(), new ObjectMapper(), HttpClient.newHttpClient(),
                base, false);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void respond(String path, int status, String body) {
        server.createContext(path, exchange -> {
            lastMethod.set(exchange.getRequestMethod());
            lastPath.set(exchange.getRequestURI().getPath());
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastBody.set(readBody(exchange));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    @Test
    void createPullRequestSendsExpectedRequestAndParsesResponse() {
        respond("/repos/o/r/pulls", 201,
                "{\"number\":7,\"html_url\":\"https://github.com/o/r/pull/7\",\"state\":\"open\"}");

        CreatedPullRequest created = client.createPullRequest(TOKEN, "o", "r", "repopilot/ticket-1-patch-v1",
                "main", "fix: title", "body text");

        assertEquals(7, created.number());
        assertEquals("https://github.com/o/r/pull/7", created.url());
        assertEquals("OPEN", created.state());
        assertEquals("POST", lastMethod.get());
        assertEquals("/repos/o/r/pulls", lastPath.get());
        assertEquals("Bearer " + TOKEN, lastAuth.get());
        assertTrue(lastBody.get().contains("\"head\":\"repopilot/ticket-1-patch-v1\""));
        assertTrue(lastBody.get().contains("\"base\":\"main\""));
        assertTrue(lastBody.get().contains("\"title\":\"fix: title\""));
    }

    @Test
    void createPullRequestMaps401WithoutLeakingToken() {
        respond("/repos/o/r/pulls", 401, "{\"message\":\"Bad credentials\"}");

        BizException e = assertThrows(BizException.class,
                () -> client.createPullRequest(TOKEN, "o", "r", "b", "main", "t", "b"));

        assertEquals(ErrorCode.GITHUB_API_ERROR, e.errorCode());
        assertTrue(e.getMessage().contains("401"));
        assertFalse(e.getMessage().contains(TOKEN));
    }

    @Test
    void createPullRequestMaps422ToGithubApiError() {
        respond("/repos/o/r/pulls", 422, "{\"message\":\"Validation Failed\"}");

        BizException e = assertThrows(BizException.class,
                () -> client.createPullRequest(TOKEN, "o", "r", "b", "main", "t", "b"));

        assertEquals(ErrorCode.GITHUB_API_ERROR, e.errorCode());
        assertTrue(e.getMessage().contains("422"));
    }

    @Test
    void fetchPullRequestMapsOpenStateAndHeadSha() {
        respond("/repos/o/r/pulls/7", 200,
                "{\"state\":\"open\",\"merged\":false,\"head\":{\"sha\":\"abc1234\"}}");

        PullRequestStatus status = client.fetchPullRequest(TOKEN, "o", "r", 7);

        assertEquals("OPEN", status.state());
        assertEquals("abc1234", status.headSha());
        assertEquals("GET", lastMethod.get());
    }

    @Test
    void fetchPullRequestMapsMergedState() {
        respond("/repos/o/r/pulls/7", 200,
                "{\"state\":\"closed\",\"merged\":true,\"head\":{\"sha\":\"abc1234\"}}");

        PullRequestStatus status = client.fetchPullRequest(TOKEN, "o", "r", 7);

        assertEquals("MERGED", status.state());
    }

    @Test
    void fetchPullRequestMapsClosedStateWhenNotMerged() {
        respond("/repos/o/r/pulls/7", 200,
                "{\"state\":\"closed\",\"merged\":false,\"head\":{\"sha\":\"abc1234\"}}");

        assertEquals("CLOSED", client.fetchPullRequest(TOKEN, "o", "r", 7).state());
    }

    @Test
    void fetchCiStatusSuccessFromCheckRuns() {
        respond("/repos/o/r/commits/abc1234/check-runs", 200,
                "{\"total_count\":2,\"check_runs\":[{\"name\":\"build\",\"status\":\"completed\","
                        + "\"conclusion\":\"success\"},{\"name\":\"test\",\"status\":\"completed\","
                        + "\"conclusion\":\"skipped\"}]}");

        CiState ci = client.fetchCiStatus(TOKEN, "o", "r", "abc1234");

        assertEquals("SUCCESS", ci.status());
        assertTrue(ci.summary().contains("2"));
    }

    @Test
    void fetchCiStatusFailureFromCheckRunsListsFailedNames() {
        respond("/repos/o/r/commits/abc1234/check-runs", 200,
                "{\"total_count\":2,\"check_runs\":[{\"name\":\"build\",\"status\":\"completed\","
                        + "\"conclusion\":\"success\"},{\"name\":\"test\",\"status\":\"completed\","
                        + "\"conclusion\":\"failure\"}]}");

        CiState ci = client.fetchCiStatus(TOKEN, "o", "r", "abc1234");

        assertEquals("FAILURE", ci.status());
        assertTrue(ci.summary().contains("test"));
    }

    @Test
    void fetchCiStatusPendingWhenAnyCheckIncomplete() {
        respond("/repos/o/r/commits/abc1234/check-runs", 200,
                "{\"total_count\":2,\"check_runs\":[{\"name\":\"build\",\"status\":\"in_progress\","
                        + "\"conclusion\":null},{\"name\":\"test\",\"status\":\"completed\","
                        + "\"conclusion\":\"success\"}]}");

        CiState ci = client.fetchCiStatus(TOKEN, "o", "r", "abc1234");

        assertEquals("PENDING", ci.status());
        assertTrue(ci.summary().contains("1"));
    }

    @Test
    void fetchCiStatusFallsBackToCombinedStatusWhenNoCheckRuns() {
        respond("/repos/o/r/commits/abc1234/check-runs", 200, "{\"total_count\":0,\"check_runs\":[]}");
        respond("/repos/o/r/commits/abc1234/status", 200,
                "{\"state\":\"success\",\"statuses\":[{\"context\":\"ci\"}]}");

        CiState ci = client.fetchCiStatus(TOKEN, "o", "r", "abc1234");

        assertEquals("SUCCESS", ci.status());
        assertTrue(ci.summary().contains("1"));
    }

    @Test
    void fetchCiStatusPendingWhenNoChecksNorStatuses() {
        respond("/repos/o/r/commits/abc1234/check-runs", 200, "{\"total_count\":0,\"check_runs\":[]}");
        respond("/repos/o/r/commits/abc1234/status", 200, "{\"state\":\"pending\",\"statuses\":[]}");

        CiState ci = client.fetchCiStatus(TOKEN, "o", "r", "abc1234");

        assertEquals("PENDING", ci.status());
        assertTrue(ci.summary().contains("尚未检测到 CI 检查"));
    }

    @Test
    void closePullRequestSendsPatchWithClosedState() {
        respond("/repos/o/r/pulls/7", 200, "{\"number\":7,\"state\":\"closed\"}");

        client.closePullRequest(TOKEN, "o", "r", 7);

        assertEquals("PATCH", lastMethod.get());
        assertEquals("{\"state\":\"closed\"}", lastBody.get());
    }

    @Test
    void invalidJsonResponseMapsToGithubApiError() {
        respond("/repos/o/r/pulls/7", 200, "not-json");

        BizException e = assertThrows(BizException.class, () -> client.fetchPullRequest(TOKEN, "o", "r", 7));
        assertEquals(ErrorCode.GITHUB_API_ERROR, e.errorCode());
    }
}
