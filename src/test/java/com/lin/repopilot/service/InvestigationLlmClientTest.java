package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.config.AppProperties;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.TimeoutException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class InvestigationLlmClientTest {

    @Test
    void acceptsValidConfiguration() {
        AppProperties props = new AppProperties();
        assertDoesNotThrow(() -> InvestigationLlmClient.validateConfig(props.getInvestigation()));

        AppProperties.Investigation cfg = new AppProperties.Investigation();
        cfg.setModel("glm-4-flash");
        cfg.setBaseUrl("https://open.bigmodel.cn/api/paas/v4");
        cfg.setTemperature(0.3);
        cfg.setRequestTimeoutSeconds(60);
        cfg.setMaxRetries(0);
        cfg.setMaxSteps(10);
        cfg.setMaxDurationSeconds(120);
        cfg.setMaxToolCallsPerStep(3);
        cfg.setMaxToolResultChars(4000);
        cfg.setMaxQuestionChars(2000);
        cfg.setMaxEvidenceItems(12);
        assertDoesNotThrow(() -> InvestigationLlmClient.validateConfig(cfg));
    }

    @Test
    void rejectsInvalidConfigurationValues() {
        AppProperties.Investigation blankModel = new AppProperties.Investigation();
        blankModel.setModel(" ");
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(blankModel)).getMessage()
                .contains("repopilot.investigation.model"));

        AppProperties.Investigation httpUrl = new AppProperties.Investigation();
        httpUrl.setBaseUrl("http://open.bigmodel.cn/api/paas/v4");
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(httpUrl)).getMessage()
                .contains("base-url"));

        AppProperties.Investigation badTemp = new AppProperties.Investigation();
        badTemp.setTemperature(2.5);
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(badTemp)).getMessage()
                .contains("temperature"));

        AppProperties.Investigation badSteps = new AppProperties.Investigation();
        badSteps.setMaxSteps(0);
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(badSteps)).getMessage()
                .contains("max-steps"));

        AppProperties.Investigation badEvidence = new AppProperties.Investigation();
        badEvidence.setMaxEvidenceItems(0);
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(badEvidence)).getMessage()
                .contains("max-evidence-items"));

        AppProperties.Investigation badPool = new AppProperties.Investigation();
        badPool.setCorePoolSize(2);
        badPool.setMaxPoolSize(1);
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(badPool)).getMessage().contains("线程池"));

        AppProperties.Investigation tooLongQuestion = new AppProperties.Investigation();
        tooLongQuestion.setMaxQuestionChars(2001);
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(tooLongQuestion)).getMessage()
                .contains("max-question-chars"));

        AppProperties.Investigation tooLongModel = new AppProperties.Investigation();
        tooLongModel.setModel("m".repeat(101));
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(tooLongModel)).getMessage()
                .contains("model"));
    }

    @Test
    void missingApiKeyDoesNotFailStartupButBlocksChat() {
        AppProperties props = new AppProperties();
        InvestigationLlmClient client = new InvestigationLlmClient(props);
        assertDoesNotThrow(client::init);
        assertFalse(client.isConfigured());
        assertEquals("glm-4-flash", client.modelName());
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client.chat(null));
        assertTrue(error.getMessage().contains("BIGMODEL_API_KEY"));
    }

    @Test
    void sanitizeRemovesKeyAndBoundsLength() {
        AppProperties props = new AppProperties();
        props.getInvestigation().setApiKey("sk-secret-123");
        InvestigationLlmClient client = new InvestigationLlmClient(props);
        assertEquals("failed with ****", client.sanitize("failed with sk-secret-123"));
        assertEquals("a b", client.sanitize("a\nb"));
        assertEquals(500, client.sanitize("x".repeat(800)).length());
        assertEquals("", client.sanitize(null));
    }

    @Test
    void initWithApiKeyBuildsClientWithoutNetworkCall() {
        AppProperties props = new AppProperties();
        props.getInvestigation().setApiKey("sk-test");
        InvestigationLlmClient client = new InvestigationLlmClient(props);
        assertDoesNotThrow(client::init);
        assertTrue(client.isConfigured());
        assertEquals("glm-4-flash", client.modelName());
    }

    @Test
    void retriesBusinessCode1305ThenSucceeds() {
        ChatModel model = mock(ChatModel.class);
        List<Long> sleeps = new ArrayList<>();
        ChatResponse ok = response("ok");
        when(model.chat(any(ChatRequest.class)))
                .thenThrow(new RuntimeException(
                        "{\"error\":{\"code\":\"1305\",\"message\":\"该模型当前访问量过大，请您稍后再试\"}}"))
                .thenReturn(ok);
        InvestigationLlmClient client = testClient(model, sleeps);

        assertSame(ok, client.chat(request()));

        verify(model, times(2)).chat(any(ChatRequest.class));
        assertEquals(List.of(5_000L), sleeps);
    }

    @Test
    void exhausted1305RetriesTwiceWithBackoffThenAnnotatesFailure() {
        ChatModel model = mock(ChatModel.class);
        List<Long> sleeps = new ArrayList<>();
        when(model.chat(any(ChatRequest.class)))
                .thenThrow(new RuntimeException(
                        "{\"error\":{\"code\":\"1305\",\"message\":\"busy sk-test-secret\"}}"));
        InvestigationLlmClient client = testClient(model, sleeps);

        RuntimeException error = assertThrows(RuntimeException.class, () -> client.chat(request()));

        verify(model, times(3)).chat(any(ChatRequest.class));
        assertEquals(List.of(5_000L, 15_000L), sleeps);
        assertTrue(error.getMessage().contains("\"code\":\"1305\""));
        assertTrue(error.getMessage().contains("已自动重试 2 次，共 3 次尝试"));
        assertFalse(error.getMessage().contains("sk-test-secret"));
        assertTrue(error.getMessage().contains("****"));
    }

    @Test
    void permanentErrorAfterTransientRetryIsThrownAsIs() {
        ChatModel model = mock(ChatModel.class);
        List<Long> sleeps = new ArrayList<>();
        RuntimeException busy = new RuntimeException(
                "{\"error\":{\"code\":\"1305\",\"message\":\"该模型当前访问量过大，请您稍后再试\"}}");
        RuntimeException balance = new RuntimeException(
                "{\"error\":{\"code\":\"1113\",\"message\":\"余额不足或无可用资源包,请充值。\"}}");
        when(model.chat(any(ChatRequest.class))).thenThrow(busy).thenThrow(balance);
        InvestigationLlmClient client = testClient(model, sleeps);

        RuntimeException error = assertThrows(RuntimeException.class, () -> client.chat(request()));

        assertSame(balance, error);
        assertEquals(List.of(5_000L), sleeps);
        verify(model, times(2)).chat(any(ChatRequest.class));
        assertFalse(error.getMessage().contains("已自动重试"));
    }

    @Test
    void exhaustedTransientErrorKeepsRetrySuffixWithinSanitizeLimit() {
        ChatModel model = mock(ChatModel.class);
        List<Long> sleeps = new ArrayList<>();
        when(model.chat(any(ChatRequest.class)))
                .thenThrow(new RuntimeException("1305 " + "x".repeat(800)));
        InvestigationLlmClient client = testClient(model, sleeps);

        RuntimeException error = assertThrows(RuntimeException.class, () -> client.chat(request()));

        assertTrue(error.getMessage().endsWith("（瞬时错误，已自动重试 2 次，共 3 次尝试）"));
        assertEquals(500, error.getMessage().length());
    }

    @Test
    void doesNotRetryBalanceError1113() {
        ChatModel model = mock(ChatModel.class);
        List<Long> sleeps = new ArrayList<>();
        RuntimeException balance = new RuntimeException(
                "{\"error\":{\"code\":\"1113\",\"message\":\"余额不足或无可用资源包,请充值。\"}}");
        when(model.chat(any(ChatRequest.class))).thenThrow(balance);
        InvestigationLlmClient client = testClient(model, sleeps);

        RuntimeException error = assertThrows(RuntimeException.class, () -> client.chat(request()));

        assertSame(balance, error);
        verify(model, times(1)).chat(any(ChatRequest.class));
        assertTrue(sleeps.isEmpty());
    }

    @Test
    void doesNotRetryAuthenticationOrParameterErrors() {
        ChatModel authModel = mock(ChatModel.class);
        List<Long> authSleeps = new ArrayList<>();
        AuthenticationException auth = new AuthenticationException("invalid api key");
        when(authModel.chat(any(ChatRequest.class))).thenThrow(auth);
        InvestigationLlmClient authClient = testClient(authModel, authSleeps);
        assertSame(auth, assertThrows(RuntimeException.class, () -> authClient.chat(request())));
        verify(authModel, times(1)).chat(any(ChatRequest.class));
        assertTrue(authSleeps.isEmpty());

        ChatModel paramModel = mock(ChatModel.class);
        List<Long> paramSleeps = new ArrayList<>();
        InvalidRequestException param = new InvalidRequestException("invalid parameter");
        when(paramModel.chat(any(ChatRequest.class))).thenThrow(param);
        InvestigationLlmClient paramClient = testClient(paramModel, paramSleeps);
        assertSame(param, assertThrows(RuntimeException.class, () -> paramClient.chat(request())));
        verify(paramModel, times(1)).chat(any(ChatRequest.class));
        assertTrue(paramSleeps.isEmpty());
    }

    @Test
    void retriesHttp429AndTimeoutThenSucceeds() {
        List<RuntimeException> transientErrors = List.of(
                new HttpException(429, "too many requests"),
                new HttpException(503, "service unavailable"),
                new TimeoutException("read timed out"));
        for (RuntimeException transientError : transientErrors) {
            ChatModel model = mock(ChatModel.class);
            List<Long> sleeps = new ArrayList<>();
            ChatResponse ok = response("ok");
            when(model.chat(any(ChatRequest.class))).thenThrow(transientError).thenReturn(ok);
            InvestigationLlmClient client = testClient(model, sleeps);

            assertSame(ok, client.chat(request()));

            verify(model, times(2)).chat(any(ChatRequest.class));
            assertEquals(List.of(5_000L), sleeps);
        }
    }

    @Test
    void classifiesTransientAndPermanentErrors() {
        assertTrue(InvestigationLlmClient.isTransient(new RuntimeException(
                "{\"error\":{\"code\":\"1305\",\"message\":\"该模型当前访问量过大\"}}")));
        assertTrue(InvestigationLlmClient.isTransient(new HttpException(429, "rate limited")));
        assertTrue(InvestigationLlmClient.isTransient(new HttpException(500, "internal error")));
        assertTrue(InvestigationLlmClient.isTransient(new HttpException(502, "bad gateway")));
        assertTrue(InvestigationLlmClient.isTransient(new TimeoutException("timed out")));
        assertTrue(InvestigationLlmClient.isTransient(new RuntimeException("HTTP/1.1 503 Service Unavailable")));
        assertTrue(InvestigationLlmClient.isTransient(new RuntimeException("request timed out")));
        assertTrue(InvestigationLlmClient.isTransient(new RuntimeException("connect timeout")));
        assertTrue(InvestigationLlmClient.isTransient(new RuntimeException("上游业务码 1305")));
        assertTrue(InvestigationLlmClient.isTransient(
                new InvalidRequestException("{\"error\":{\"code\":\"1305\",\"message\":\"busy\"}}")));
        assertTrue(InvestigationLlmClient.isTransient(
                new RuntimeException("wrapped", new RuntimeException("{\"error\":{\"code\":\"1305\"}}"))));

        assertFalse(InvestigationLlmClient.isTransient(new RuntimeException(
                "{\"error\":{\"code\":\"1113\",\"message\":\"余额不足或无可用资源包,请充值。\"}}")));
        assertFalse(InvestigationLlmClient.isTransient(
                new RuntimeException("{\"error\":{\"code\":\"1305\"}}",
                        new RuntimeException("{\"error\":{\"code\":\"1113\"}}"))));
        assertFalse(InvestigationLlmClient.isTransient(new HttpException(400, "bad request")));
        assertFalse(InvestigationLlmClient.isTransient(new HttpException(401, "unauthorized")));
        assertFalse(InvestigationLlmClient.isTransient(new HttpException(404, "not found")));
        assertFalse(InvestigationLlmClient.isTransient(new AuthenticationException("bad key")));
        assertFalse(InvestigationLlmClient.isTransient(new InvalidRequestException("invalid parameter")));
        assertFalse(InvestigationLlmClient.isTransient(new RuntimeException("unknown failure")));
        assertFalse(InvestigationLlmClient.isTransient(null));
    }

    private static InvestigationLlmClient testClient(ChatModel model, List<Long> sleeps) {
        AppProperties props = new AppProperties();
        props.getInvestigation().setApiKey("sk-test-secret");
        props.getInvestigation().setModel("glm-4-flash");
        return new InvestigationLlmClient(props, model, "glm-4-flash", sleeps::add);
    }

    private static ChatRequest request() {
        return ChatRequest.builder().messages(UserMessage.from("hi")).build();
    }

    private static ChatResponse response(String text) {
        return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
    }
}
