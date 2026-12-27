package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Fail-closed shared-secret authentication for the event ingestion API. The token comes only from
 * the REPOPILOT_INGEST_TOKEN process environment variable (resolved by Spring's relaxed property
 * binding without touching application.properties), is never stored in the database, and is never
 * logged. When no token is configured the ingest endpoint returns 503 instead of accepting events.
 */
@Component
public class EventIngestAuth {

    private final String configuredToken;

    public EventIngestAuth(@Value("${REPOPILOT_INGEST_TOKEN:}") String configuredToken) {
        this.configuredToken = configuredToken == null ? "" : configuredToken.trim();
    }

    public void require(String presentedToken) {
        if (configuredToken.isEmpty()) {
            throw new BizException(ErrorCode.INGEST_NOT_CONFIGURED,
                    "事件接入鉴权未配置：请在进程环境注入 REPOPILOT_INGEST_TOKEN");
        }
        if (presentedToken == null || presentedToken.isEmpty()
                || !MessageDigest.isEqual(configuredToken.getBytes(StandardCharsets.UTF_8),
                        presentedToken.getBytes(StandardCharsets.UTF_8))) {
            throw new BizException(ErrorCode.EVENT_AUTH_FAILED, "事件接入鉴权失败");
        }
    }
}
