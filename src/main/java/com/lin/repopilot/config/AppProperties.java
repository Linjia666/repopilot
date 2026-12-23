package com.lin.repopilot.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "repopilot")
public class AppProperties {

    private final Workspace workspace = new Workspace();
    private final Repo repo = new Repo();
    private final Clone clone = new Clone();
    private final Github github = new Github();
    private final Index index = new Index();
    private final Proxy proxy = new Proxy();
    private final Investigation investigation = new Investigation();

    @Data
    public static class Workspace {
        private String root = "workspace";
        private long quotaMb = 500;
    }

    @Data
    public static class Repo {
        private long maxSizeMb = 200;
        private int maxFiles = 20000;
    }

    @Data
    public static class Clone {
        private int timeoutSeconds = 120;
        private int corePoolSize = 2;
        private int maxPoolSize = 2;
        private int queueCapacity = 20;
    }

    @Data
    public static class Github {
        private String apiBaseUrl = "https://api.github.com";
        private String token = "";
        private int connectTimeoutSeconds = 5;
        private int readTimeoutSeconds = 15;
    }

    @Data
    public static class Index {
        private String languageLevel = "JAVA_21";
        private int corePoolSize = 1;
        private int maxPoolSize = 1;
        private int queueCapacity = 10;
        private long minFreeMb = 64;
    }

    @Data
    public static class Proxy {
        private boolean enabled = false;
        private String host = "";
        private int port = 0;
    }

    @Data
    public static class Investigation {
        private String apiKey = "";
        private String model = "glm-4-flash";
        private String baseUrl = "https://open.bigmodel.cn/api/paas/v4";
        private double temperature = 0.3;
        private int requestTimeoutSeconds = 60;
        private int maxRetries = 0;
        private int maxSteps = 10;
        private int maxDurationSeconds = 120;
        private int maxToolCallsPerStep = 3;
        private int maxToolResultChars = 4000;
        private int maxQuestionChars = 2000;
        private int maxEvidenceItems = 12;
        private int corePoolSize = 1;
        private int maxPoolSize = 1;
        private int queueCapacity = 10;
    }
}
