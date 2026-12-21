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
}
