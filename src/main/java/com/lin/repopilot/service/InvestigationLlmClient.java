package com.lin.repopilot.service;

import com.lin.repopilot.config.AppProperties;
import dev.langchain4j.http.client.jdk.JdkHttpClient;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatModel;
import jakarta.annotation.PostConstruct;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * LangChain4j client for the Zhipu OpenAI-compatible endpoint. The API key comes from the
 * BIGMODEL_API_KEY environment variable only and is never logged or included in error messages.
 * The HTTP client explicitly uses NO_PROXY so the optional JVM-wide proxy configured for GitHub
 * (ProxyConfig) never routes LLM traffic.
 */
@Component
public class InvestigationLlmClient {

    /** Connection setup is capped so a dead proxy/host does not consume the whole request timeout. */
    private static final int CONNECT_TIMEOUT_CAP_SECONDS = 15;

    private final AppProperties properties;
    private ChatModel chatModel;
    private String modelName;

    public InvestigationLlmClient(AppProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void init() {
        AppProperties.Investigation cfg = properties.getInvestigation();
        validateConfig(cfg);
        this.modelName = cfg.getModel().trim();
        if (cfg.getApiKey() == null || cfg.getApiKey().isBlank()) {
            this.chatModel = null;
            return;
        }
        HttpClient.Builder httpClient = HttpClient.newBuilder()
                .proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(
                        Math.min(cfg.getRequestTimeoutSeconds(), CONNECT_TIMEOUT_CAP_SECONDS)));
        this.chatModel = OpenAiChatModel.builder()
                .apiKey(cfg.getApiKey().trim())
                .baseUrl(cfg.getBaseUrl().trim())
                .modelName(this.modelName)
                .temperature(cfg.getTemperature())
                .timeout(Duration.ofSeconds(cfg.getRequestTimeoutSeconds()))
                .maxRetries(cfg.getMaxRetries())
                .logRequests(false)
                .logResponses(false)
                .httpClientBuilder(JdkHttpClient.builder().httpClientBuilder(httpClient))
                .build();
    }

    public boolean isConfigured() {
        return chatModel != null;
    }

    public String modelName() {
        return modelName;
    }

    public ChatResponse chat(ChatRequest request) {
        if (chatModel == null) {
            throw new IllegalStateException("未配置 BIGMODEL_API_KEY 环境变量，调查任务无法调用模型");
        }
        return chatModel.chat(request);
    }

    /**
     * Removes the configured API key from any error text and bounds its length before it is stored.
     */
    public String sanitize(String text) {
        if (text == null) {
            return "";
        }
        String clean = text.replaceAll("[\\r\\n]+", " ").trim();
        String key = properties.getInvestigation().getApiKey();
        if (key != null && !key.isBlank()) {
            clean = clean.replace(key, "****").replace(key.trim(), "****");
        }
        return clean.length() > 500 ? clean.substring(0, 500) : clean;
    }

    public static void validateConfig(AppProperties.Investigation cfg) {
        if (cfg == null) {
            throw new IllegalStateException("repopilot.investigation 配置缺失");
        }
        if (cfg.getModel() == null || cfg.getModel().isBlank()) {
            throw new IllegalStateException("repopilot.investigation.model 不能为空");
        }
        if (cfg.getModel().trim().length() > 100) {
            throw new IllegalStateException("repopilot.investigation.model 长度不能超过 100");
        }
        String baseUrl = cfg.getBaseUrl();
        if (baseUrl == null || !baseUrl.trim().startsWith("https://")) {
            throw new IllegalStateException("repopilot.investigation.base-url 必须是 https 地址");
        }
        if (Double.isNaN(cfg.getTemperature()) || cfg.getTemperature() < 0.0 || cfg.getTemperature() > 2.0) {
            throw new IllegalStateException("repopilot.investigation.temperature 必须在 0-2 之间");
        }
        if (cfg.getRequestTimeoutSeconds() < 1 || cfg.getRequestTimeoutSeconds() > 600) {
            throw new IllegalStateException("repopilot.investigation.request-timeout-seconds 必须在 1-600 之间");
        }
        if (cfg.getMaxRetries() < 0 || cfg.getMaxRetries() > 5) {
            throw new IllegalStateException("repopilot.investigation.max-retries 必须在 0-5 之间");
        }
        if (cfg.getMaxSteps() < 1 || cfg.getMaxSteps() > 50) {
            throw new IllegalStateException("repopilot.investigation.max-steps 必须在 1-50 之间");
        }
        if (cfg.getMaxDurationSeconds() < 1 || cfg.getMaxDurationSeconds() > 3600) {
            throw new IllegalStateException("repopilot.investigation.max-duration-seconds 必须在 1-3600 之间");
        }
        if (cfg.getMaxToolCallsPerStep() < 1 || cfg.getMaxToolCallsPerStep() > 20) {
            throw new IllegalStateException("repopilot.investigation.max-tool-calls-per-step 必须在 1-20 之间");
        }
        if (cfg.getMaxToolResultChars() < 200 || cfg.getMaxToolResultChars() > 20000) {
            throw new IllegalStateException("repopilot.investigation.max-tool-result-chars 必须在 200-20000 之间");
        }
        if (cfg.getMaxQuestionChars() < 1 || cfg.getMaxQuestionChars() > 2000) {
            throw new IllegalStateException("repopilot.investigation.max-question-chars 必须在 1-2000 之间");
        }
        if (cfg.getMaxEvidenceItems() < 1 || cfg.getMaxEvidenceItems() > 50) {
            throw new IllegalStateException("repopilot.investigation.max-evidence-items 必须在 1-50 之间");
        }
        if (cfg.getCorePoolSize() < 1 || cfg.getMaxPoolSize() < cfg.getCorePoolSize()
                || cfg.getQueueCapacity() < 0) {
            throw new IllegalStateException("repopilot.investigation 线程池配置非法");
        }
    }
}
