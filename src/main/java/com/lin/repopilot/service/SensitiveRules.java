package com.lin.repopilot.service;

import java.util.Locale;

public final class SensitiveRules {

    private SensitiveRules() {
    }

    public static boolean isSensitive(String fileName) {
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".env.example") || lower.endsWith(".env.sample")) {
            return false;
        }
        if (lower.equals(".env") || lower.startsWith(".env.")) {
            return true;
        }
        if (lower.endsWith(".pem") || lower.endsWith(".key") || lower.endsWith(".p12")
                || lower.endsWith(".pfx") || lower.endsWith(".jks") || lower.endsWith(".ppk")
                || lower.endsWith(".keystore")) {
            return true;
        }
        if (lower.startsWith("id_rsa") || lower.startsWith("id_dsa")
                || lower.startsWith("id_ecdsa") || lower.startsWith("id_ed25519")) {
            return true;
        }
        return lower.equals(".git-credentials") || lower.equals(".netrc") || lower.equals(".htpasswd");
    }
}
