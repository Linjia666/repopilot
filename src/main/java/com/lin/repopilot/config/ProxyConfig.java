package com.lin.repopilot.config;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * JGit's HTTP transport reads {@code ProxySelector.getDefault()} when a transport is created,
 * so enabling the proxy means installing a JVM-wide default selector before any clone starts.
 * GitHubApiClient also receives the same selector explicitly.
 */
@Component
public class ProxyConfig {

    private static final Logger log = LoggerFactory.getLogger(ProxyConfig.class);

    private final AppProperties properties;
    private ProxySelector previous;

    public ProxyConfig(AppProperties properties) {
        this.properties = properties;
    }

    public static ProxySelector buildSelector(AppProperties.Proxy proxy) {
        if (!proxy.isEnabled()) {
            return null;
        }
        String host = proxy.getHost() == null ? "" : proxy.getHost().trim();
        if (host.isEmpty()) {
            throw new IllegalStateException("repopilot.proxy.enabled=true 时 repopilot.proxy.host 不能为空");
        }
        if (proxy.getPort() < 1 || proxy.getPort() > 65535) {
            throw new IllegalStateException("repopilot.proxy.enabled=true 时 repopilot.proxy.port 必须在 1-65535 之间");
        }
        return ProxySelector.of(new InetSocketAddress(host, proxy.getPort()));
    }

    @PostConstruct
    public void init() {
        ProxySelector selector = buildSelector(properties.getProxy());
        if (selector != null) {
            previous = ProxySelector.getDefault();
            ProxySelector.setDefault(selector);
            log.info("HTTP proxy enabled for GitHub API and JGit: {}:{}",
                    properties.getProxy().getHost().trim(), properties.getProxy().getPort());
        }
    }

    @PreDestroy
    public void restore() {
        if (previous != null) {
            ProxySelector.setDefault(previous);
            previous = null;
        }
    }
}
