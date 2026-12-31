package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.config.PullRequestSettings;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class PullRequestSettingsTest {

    private static PullRequestSettings envSettings(Map<String, String> env) {
        return new PullRequestSettings(env::get);
    }

    @Test
    void tokenIsTrimmedAndConfigured() {
        PullRequestSettings prs = envSettings(Map.of(
                PullRequestSettings.ENV_TOKEN, "  ghp_exampletoken1234567890  "));
        assertEquals("ghp_exampletoken1234567890", prs.token());
        assertTrue(prs.isTokenConfigured());
    }

    @Test
    void blankOrMissingTokenIsTreatedAsUnset() {
        assertNull(envSettings(Map.of()).token());
        assertFalse(envSettings(Map.of()).isTokenConfigured());
        PullRequestSettings blank = envSettings(Map.of(PullRequestSettings.ENV_TOKEN, "   "));
        assertNull(blank.token());
        assertFalse(blank.isTokenConfigured());
    }

    @Test
    void tokenIgnoresSpringPropertySourcesAndOnlyUsesProcessEnvironment() {
        // MockEnvironment stands in for Spring's PropertySource chain (application.properties,
        // systemProperties, test properties). It must never be consulted for write credentials.
        MockEnvironment springChain = new MockEnvironment()
                .withProperty(PullRequestSettings.ENV_TOKEN, "ghp_fromSpringPropertySource")
                .withProperty(PullRequestSettings.ENV_ALLOWED_REPOS, "Linjia666/demo");
        assertEquals("ghp_fromSpringPropertySource", springChain.getProperty(PullRequestSettings.ENV_TOKEN));

        PullRequestSettings prs = envSettings(Map.of());

        assertNull(prs.token());
        assertFalse(prs.isTokenConfigured());
        assertFalse(prs.isRepoAllowed("Linjia666", "demo"));
    }

    @Test
    void whitelistIsTrimmedLowerCasedAndCaseInsensitive() {
        PullRequestSettings prs = envSettings(Map.of(
                PullRequestSettings.ENV_ALLOWED_REPOS, " Linjia666/Demo , other/Repo , ,"));
        assertEquals(Set.of("linjia666/demo", "other/repo"), prs.allowedRepos());
        assertTrue(prs.isRepoAllowed("Linjia666", "Demo"));
        assertTrue(prs.isRepoAllowed("OTHER", "repo"));
        assertFalse(prs.isRepoAllowed("attacker", "repo"));
        assertFalse(prs.isRepoAllowed(null, "repo"));
    }

    @Test
    void emptyWhitelistFailsClosed() {
        PullRequestSettings unset = envSettings(Map.of());
        assertTrue(unset.allowedRepos().isEmpty());
        assertFalse(unset.isRepoAllowed("Linjia666", "repopilot-phase16-demo"));

        PullRequestSettings blank = envSettings(Map.of(PullRequestSettings.ENV_ALLOWED_REPOS, "  ,  "));
        assertFalse(blank.isRepoAllowed("Linjia666", "repopilot-phase16-demo"));
    }

    @Test
    void publicBaseUrlIsNormalizedAndInvalidSchemesRejected() {
        assertEquals("https://repopilot.example.test",
                envSettings(Map.of(PullRequestSettings.ENV_PUBLIC_BASE_URL,
                        "https://repopilot.example.test/")).publicBaseUrl());

        assertNull(envSettings(Map.of(PullRequestSettings.ENV_PUBLIC_BASE_URL,
                "file:///etc/passwd")).publicBaseUrl());
        assertNull(envSettings(Map.of()).publicBaseUrl());
    }

    @Test
    void toStringMasksTokenAndBaseUrl() {
        String text = envSettings(Map.of(
                PullRequestSettings.ENV_TOKEN, "ghp_supersecrettoken1234567890",
                PullRequestSettings.ENV_ALLOWED_REPOS, "Linjia666/demo",
                PullRequestSettings.ENV_PUBLIC_BASE_URL, "https://repopilot.example.test")).toString();
        assertFalse(text.contains("ghp_supersecrettoken1234567890"));
        assertFalse(text.contains("repopilot.example.test"));
        assertTrue(text.contains("***"));
        assertTrue(text.contains("linjia666/demo"));
    }
}
