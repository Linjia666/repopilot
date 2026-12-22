package com.lin.repopilot.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import org.junit.jupiter.api.Test;

class ProxyConfigTest {

    @Test
    void disabledProxyBuildsNoSelector() {
        AppProperties.Proxy proxy = new AppProperties.Proxy();
        assertNull(ProxyConfig.buildSelector(proxy));
    }

    @Test
    void enabledProxyRequiresHostAndValidPort() {
        AppProperties.Proxy proxy = new AppProperties.Proxy();
        proxy.setEnabled(true);
        proxy.setHost(" ");
        proxy.setPort(7897);
        assertThrows(IllegalStateException.class, () -> ProxyConfig.buildSelector(proxy));

        proxy.setHost("127.0.0.1");
        proxy.setPort(0);
        assertThrows(IllegalStateException.class, () -> ProxyConfig.buildSelector(proxy));

        proxy.setPort(70000);
        assertThrows(IllegalStateException.class, () -> ProxyConfig.buildSelector(proxy));
    }

    @Test
    void enabledProxySelectsConfiguredHttpProxy() {
        AppProperties.Proxy proxy = new AppProperties.Proxy();
        proxy.setEnabled(true);
        proxy.setHost("127.0.0.1");
        proxy.setPort(7897);
        ProxySelector selector = ProxyConfig.buildSelector(proxy);
        Proxy selected = selector.select(URI.create("https://api.github.com/repos/a/b")).get(0);
        InetSocketAddress address = (InetSocketAddress) selected.address();
        assertEquals("127.0.0.1", address.getHostString());
        assertEquals(7897, address.getPort());
    }
}
