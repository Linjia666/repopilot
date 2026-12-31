package com.lin.repopilot.config;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Write-side GitHub PR settings read exclusively from the process environment (never from
 * application.properties or JVM system properties, never persisted). The default constructor binds
 * the lookup to {@link System#getenv(String)}. The token is only ever returned for in-process use
 * and is masked in {@link #toString()}. The repository whitelist fails closed: when empty or unset
 * no repository is allowed to receive a branch/PR write.
 */
@Component
public class PullRequestSettings {

    public static final String ENV_TOKEN = "REPOPILOT_GITHUB_TOKEN";
    public static final String ENV_ALLOWED_REPOS = "REPOPILOT_PR_ALLOWED_REPOS";
    public static final String ENV_PUBLIC_BASE_URL = "REPOPILOT_PUBLIC_BASE_URL";

    private final Function<String, String> environmentLookup;

    @Autowired
    public PullRequestSettings() {
        this(System::getenv);
    }

    /** Test seam: production code always uses the no-arg constructor bound to the process env. */
    public PullRequestSettings(Function<String, String> environmentLookup) {
        this.environmentLookup = environmentLookup;
    }

    /** Trimmed token, or null when unset/blank. Never log or persist the returned value. */
    public String token() {
        String raw = environmentLookup.apply(ENV_TOKEN);
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public boolean isTokenConfigured() {
        return token() != null;
    }

    /** Lower-cased {@code owner/name} entries; empty set when unset/blank (fail closed). */
    public Set<String> allowedRepos() {
        String raw = environmentLookup.apply(ENV_ALLOWED_REPOS);
        if (raw == null || raw.isBlank()) {
            return Collections.emptySet();
        }
        Set<String> allowed = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String entry = part.trim().toLowerCase(Locale.ROOT);
            if (!entry.isEmpty()) {
                allowed.add(entry);
            }
        }
        return Collections.unmodifiableSet(allowed);
    }

    public boolean isRepoAllowed(String owner, String name) {
        if (owner == null || name == null) {
            return false;
        }
        return allowedRepos().contains((owner.trim() + "/" + name.trim()).toLowerCase(Locale.ROOT));
    }

    /** Optional base URL used only to link back to the ticket page; null when unset/invalid. */
    public String publicBaseUrl() {
        String raw = environmentLookup.apply(ENV_PUBLIC_BASE_URL);
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            return null;
        }
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    @Override
    public String toString() {
        return "PullRequestSettings{token=" + (isTokenConfigured() ? "***" : "<unset>")
                + ", allowedRepos=" + allowedRepos()
                + ", publicBaseUrl=" + (publicBaseUrl() == null ? "<unset>" : "***") + "}";
    }
}
