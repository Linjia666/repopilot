package com.lin.repopilot.service;

import com.lin.repopilot.config.AppProperties;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.NonRetriableException;
import dev.langchain4j.exception.RetriableException;
import dev.langchain4j.http.client.jdk.JdkHttpClient;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatModel;
import jakarta.annotation.PostConstruct;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.function.LongConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * LangChain4j client for the Zhipu OpenAI-compatible endpoint. The API key comes from the
 * BIGMODEL_API_KEY environment variable only and is never logged or included in error messages.
 * Transient provider failures (HTTP 429, 5xx, timeouts, Zhipu code 1305) are retried at most
 * twice with 5s/15s backoff inside this client; permanent failures (1113 balance, authentication,
 * invalid parameters) fail immediately. Retries happen inside one chat call, so they do not
 * consume the investigation's llmRounds budget. The HTTP client explicitly uses NO_PROXY so the
 * optional JVM-wide proxy configured for GitHub (ProxyConfig) never routes LLM traffic.
 */
@Component
public class InvestigationLlmClient {

    private static final Logger log = LoggerFactory.getLogger(InvestigationLlmClient.class);

    /** Connection setup is capped so a dead proxy/host does not consume the whole request timeout. */
    private static final int CONNECT_TIMEOUT_CAP_SECONDS = 15;
    /** Backoff delays before each retry; the number of retries is derived from this array. */
    private static final long[] TRANSIENT_BACKOFF_MS = {5_000L, 15_000L};
    /** Transient provider errors are retried at most twice in addition to the first attempt. */
    private static final int MAX_TRANSIENT_RETRIES = TRANSIENT_BACKOFF_MS.length;
    private static final int MAX_ERROR_CHARS = 500;
    private static final int MAX_CAUSE_DEPTH = 10;
    private static final Pattern BUSINESS_CODE_PATTERN = Pattern.compile("\"code\"\\s*:\\s*\"?(\\d+)\"?");
    private static final Pattern STANDALONE_1305_PATTERN = Pattern.compile("(?<!\\d)1305(?!\\d)");
    private static final Pattern STANDALONE_1113_PATTERN = Pattern.compile("(?<!\\d)1113(?!\\d)");
    private static final Pattern HTTP_TRANSIENT_PATTERN =
            Pattern.compile("(?i)(?:http(?:/\\d(?:\\.\\d)?)?|status(?:\\s*code)?)\\D{0,8}(?:429|5\\d{2})\\b");
    private static final Pattern TIMEOUT_TEXT_PATTERN = Pattern.compile("(?i)(timed?\\s*out|timeout)");

    private final AppProperties properties;
    private final LongConsumer sleeper;
    private ChatModel chatModel;
    private String modelName;

    @Autowired
    public InvestigationLlmClient(AppProperties properties) {
        this(properties, null, null, InvestigationLlmClient::sleep);
    }

    InvestigationLlmClient(AppProperties properties, ChatModel chatModel, String modelName, LongConsumer sleeper) {
        this.properties = properties;
        this.chatModel = chatModel;
        this.modelName = modelName;
        this.sleeper = sleeper == null ? InvestigationLlmClient::sleep : sleeper;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("重试等待被中断", e);
        }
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
        int retriesUsed = 0;
        while (true) {
            try {
                return chatModel.chat(request);
            } catch (RuntimeException e) {
                if (!isTransient(e)) {
                    // Permanent errors are always thrown untouched, even after earlier transient retries.
                    throw e;
                }
                if (retriesUsed >= MAX_TRANSIENT_RETRIES) {
                    String suffix = "（瞬时错误，已自动重试 " + retriesUsed
                            + " 次，共 " + (retriesUsed + 1) + " 次尝试）";
                    throw new RuntimeException(truncateForSuffix(errorSummary(e), suffix) + suffix, e);
                }
                long delay = TRANSIENT_BACKOFF_MS[retriesUsed];
                retriesUsed++;
                log.warn("模型调用瞬时错误，第 {}/{} 次重试前等待 {}ms：{}",
                        retriesUsed, MAX_TRANSIENT_RETRIES, delay, errorSummary(e));
                sleeper.accept(delay);
            }
        }
    }

    private static String truncateForSuffix(String summary, String suffix) {
        int maxBase = MAX_ERROR_CHARS - suffix.length();
        if (maxBase < 1) {
            return "";
        }
        return summary.length() > maxBase ? summary.substring(0, maxBase) : summary;
    }

    private String errorSummary(Throwable error) {
        String raw = error.getMessage();
        if (raw == null || raw.isBlank()) {
            return sanitize(error.getClass().getSimpleName());
        }
        return sanitize(raw);
    }

    /**
     * Classifies provider/client failures into transient errors worth retrying (HTTP 429, 5xx,
     * request timeouts and Zhipu business code 1305 "busy") versus permanent errors (1113 balance,
     * authentication, invalid parameters) that must fail immediately.
     */
    static boolean isTransient(Throwable error) {
        if (error == null) {
            return false;
        }
        List<Throwable> chain = new ArrayList<>();
        for (Throwable current = error; current != null && chain.size() < MAX_CAUSE_DEPTH; current = current.getCause()) {
            if (chain.contains(current)) {
                break;
            }
            chain.add(current);
        }
        boolean has1305 = false;
        boolean has1113 = false;
        boolean hasPermanentSignal = false;
        boolean hasTimeout = false;
        boolean transientByTypeOrText = false;
        for (Throwable current : chain) {
            String message = current.getMessage() == null ? "" : current.getMessage();
            Integer code = extractBusinessCode(message);
            if ((code != null && code == 1113) || STANDALONE_1113_PATTERN.matcher(message).find()) {
                has1113 = true;
            }
            if ((code != null && code == 1305) || STANDALONE_1305_PATTERN.matcher(message).find()) {
                has1305 = true;
            }
            if (current instanceof RetriableException) {
                transientByTypeOrText = true;
            }
            if (current instanceof HttpException httpException) {
                int status = httpException.statusCode();
                if (status == 429 || (status >= 500 && status < 600)) {
                    transientByTypeOrText = true;
                } else if (status >= 400 && status < 500) {
                    hasPermanentSignal = true;
                }
            }
            if (current instanceof HttpTimeoutException || current instanceof SocketTimeoutException
                    || current instanceof TimeoutException) {
                hasTimeout = true;
            }
            if (current instanceof NonRetriableException) {
                hasPermanentSignal = true;
            }
            if (HTTP_TRANSIENT_PATTERN.matcher(message).find() || TIMEOUT_TEXT_PATTERN.matcher(message).find()) {
                transientByTypeOrText = true;
            }
        }
        // Business code 1113 (balance) wins over everything else; 1305 wins over type-based signals
        // because the provider may wrap it in a non-retriable HTTP 4xx exception.
        if (has1113) {
            return false;
        }
        if (has1305) {
            return true;
        }
        if (hasPermanentSignal) {
            return false;
        }
        return hasTimeout || transientByTypeOrText;
    }

    private static Integer extractBusinessCode(String message) {
        if (message == null || message.isEmpty()) {
            return null;
        }
        Matcher matcher = BUSINESS_CODE_PATTERN.matcher(message);
        if (!matcher.find()) {
            return null;
        }
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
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
        return clean.length() > MAX_ERROR_CHARS ? clean.substring(0, MAX_ERROR_CHARS) : clean;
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
