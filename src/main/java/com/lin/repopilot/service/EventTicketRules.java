package com.lin.repopilot.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Pure, deterministic event classification and fingerprinting. No LLM is involved in deciding
 * whether an event creates a ticket, whether it is noise, or which repository/snapshot it maps to.
 */
@Component
public class EventTicketRules {

    public static final Set<String> SEVERITIES = Set.of("ERROR", "FATAL", "WARN", "INFO");
    public static final Set<String> EVENT_TYPES = Set.of("EXCEPTION", "ANOMALY", "HEALTH", "NOISE");
    public static final Set<String> NOISE_ERROR_TYPES = Set.of(
            "EXPECTED_BUSINESS_REJECTION", "HEALTH_CHECK", "CLIENT_DISCONNECT");
    public static final String STATUS_TICKET_CREATED = "TICKET_CREATED";
    public static final String STATUS_MERGED = "MERGED";
    public static final String STATUS_NOISE = "NO_TICKET_NOISE";
    public static final String STATUS_UNMAPPED = "NO_TICKET_UNMAPPED";
    public static final String STATUS_RECEIVED = "RECEIVED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String TICKET_AUDIT_ACTOR = "EVENT_INGEST";
    public static final String TICKET_REPORTER = "event-ingest";

    public record Decision(boolean createTicket, String status, String decisionReason,
                           String priority, String bugType) {
    }

    public record Fingerprint(String value, String source) {
    }

    public Decision decide(String severity, String eventType, String errorType, boolean mapped) {
        if ("WARN".equals(severity) || "INFO".equals(severity)
                || "HEALTH".equals(eventType) || "NOISE".equals(eventType)
                || (errorType != null && NOISE_ERROR_TYPES.contains(errorType))) {
            return new Decision(false, STATUS_NOISE,
                    "命中确定性噪音规则（低级别或已知噪音类型），仅记录不自动建单", null, null);
        }
        if (!mapped) {
            return new Decision(false, STATUS_UNMAPPED,
                    "服务名未映射仓库或未启用映射，仅记录不自动建单", null, null);
        }
        String priority = "FATAL".equals(severity) ? "P0" : "P1";
        String bugType = "ANOMALY".equals(eventType) ? "DATA" : "FUNCTIONAL";
        return new Decision(true, STATUS_TICKET_CREATED,
                "确定性建单规则命中：" + severity + " / " + eventType + " / " + errorType,
                priority, bugType);
    }

    /**
     * When a sanitized stack contains a recognizable exception/frame, reuse the exact ticket
     * fingerprint so storm merging and knowledge similarity agree; otherwise derive a deterministic
     * class-level business-anomaly fingerprint from serviceName + errorType (volatile business IDs
     * such as notifyId are deliberately excluded so same-class anomalies merge as a storm, and no
     * Java stack frames are ever fabricated).
     */
    public String fingerprint(String sanitizedStack, TicketTextProcessor textProcessor,
                              String serviceName, String errorType, String anomalyCode) {
        return fingerprintWithSource(sanitizedStack, textProcessor, serviceName, errorType).value();
    }

    public Fingerprint fingerprintWithSource(String sanitizedStack, TicketTextProcessor textProcessor,
                                             String serviceName, String errorType) {
        String stackFingerprint = textProcessor.fingerprint(sanitizedStack);
        if (stackFingerprint != null) {
            return new Fingerprint(stackFingerprint, "STACK");
        }
        return new Fingerprint(sha256Hex(serviceName + "|" + errorType), "ANOMALY");
    }

    public String mergeKey(String serviceName, String errorFingerprint) {
        return sha256Hex(serviceName + "|" + errorFingerprint);
    }

    public String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
