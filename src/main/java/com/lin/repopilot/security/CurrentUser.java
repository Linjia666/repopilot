package com.lin.repopilot.security;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Resolves the acting identity for human-facing write endpoints. When a real authenticated user is
 * present in the SecurityContext the authenticated username always wins over any client-supplied
 * identifier. The fallback is only reachable in standalone MockMvc unit tests (no security filter
 * chain) and in non-protected machine channels; production protected endpoints are guarded by the
 * Spring Security filter chain.
 */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static String resolve(String fallback) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)
                && authentication.getName() != null
                && !authentication.getName().isBlank()) {
            return authentication.getName();
        }
        return fallback;
    }
}
