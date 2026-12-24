package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.config.AppProperties;
import java.util.List;
import org.junit.jupiter.api.Test;

class SecretScannerTest {

    private final AppProperties properties = new AppProperties();
    private final SecretScanner scanner = new SecretScanner(properties);

    @Test
    void detectsFakeCredentialsAndOnlyStoresMaskedSnippets() {
        String java = "package demo;\n"
                + "class A {\n"
                + "  String API_KEY = \"sk-fakeFakeFake1234567890abcdef\";\n"
                + "  String token = \"ghp_fakefakefakefakefakefake123456\";\n"
                + "  String PASSWORD = \"FakePassw0rd!\";\n"
                + "  String pem = \"-----BEGIN RSA PRIVATE KEY-----\";\n"
                + "}\n";
        String props = "db.password=Sup3rFakePass!\napi.key=${API_KEY}\n";
        String yml = "client-secret: FakeClientSecret123456\ntoken: <your-token>\n";

        SecretScanner.ScanResult result = scanner.scan(List.of(
                new SecretScanner.ScanFile("src/A.java", java),
                new SecretScanner.ScanFile("application.properties", props),
                new SecretScanner.ScanFile("application.yml", yml)), 2, properties.getSecret());

        assertEquals(3, result.filesScanned());
        assertEquals(2, result.filesSkippedSensitive());
        assertFalse(result.truncated());
        assertEquals(6, result.findings().size());
        assertEquals(List.of("API_KEY", "PASSWORD", "PASSWORD", "PRIVATE_KEY", "SECRET", "TOKEN"),
                result.findings().stream().map(SecretScanner.Finding::type).sorted().toList());
        assertTrue(result.findings().stream().anyMatch(f -> f.path().equals("src/A.java")
                && f.line() == 3 && f.maskedSnippet().equals("sk***ef")));
        assertTrue(result.findings().stream().anyMatch(f -> f.path().equals("application.properties")
                && f.line() == 1 && f.maskedSnippet().equals("Su***s!") ));
        assertTrue(result.findings().stream().anyMatch(f -> f.type().equals("PRIVATE_KEY")
                && f.maskedSnippet().equals("-----BEGIN ***PRIVATE KEY-----")));
        String serialized = result.findings().stream()
                .map(f -> f.path() + ":" + f.line() + ":" + f.type() + ":" + f.maskedSnippet())
                .reduce("", (a, b) -> a + "\n" + b);
        for (String full : List.of("sk-fakeFakeFake1234567890abcdef", "ghp_fakefakefakefakefakefake123456",
                "FakePassw0rd!", "Sup3rFakePass!", "FakeClientSecret123456")) {
            assertFalse(serialized.contains(full), "full secret leaked: " + full);
        }
        // placeholders are not reported
        assertTrue(result.findings().stream().noneMatch(f -> f.path().equals("application.properties")
                && f.line() == 2));
        assertTrue(result.findings().stream().noneMatch(f -> f.path().equals("application.yml")
                && f.line() == 2));
    }

    @Test
    void redactsSecretsInLogsButKeepsPlaceholders() {
        String log = "line1 password=FakePassw0rd! ok\n"
                + "apiKey=sk-fakeFakeFake1234567890abcdef\n"
                + "url=${\"http://example\"} password=${MYSQL_ROOT_PASSWORD:}\n"
                + "-----BEGIN EC PRIVATE KEY-----\n"
                + "MIIEfakeKeyBodyLine1234567890\n"
                + "ZmFrZUJvZHlMaW5lMjM0NTY3ODkw\n"
                + "-----END EC PRIVATE KEY-----\n";
        String redacted = scanner.redactText(log, 120);
        assertTrue(redacted.contains("password=Fa***d! ok"));
        assertTrue(redacted.contains("apiKey=sk***ef"));
        assertFalse(redacted.contains("FakePassw0rd!"));
        assertFalse(redacted.contains("sk-fakeFakeFake1234567890abcdef"));
        assertTrue(redacted.contains("password=${MYSQL_ROOT_PASSWORD:}"));
        assertTrue(redacted.contains("-----BEGIN ***PRIVATE KEY-----"));
        assertFalse(redacted.contains("MIIEfakeKeyBodyLine1234567890"));
        assertFalse(redacted.contains("ZmFrZUJvZHlMaW5lMjM0NTY3ODkw"));
        assertTrue(redacted.contains("****\n****\n-----END EC PRIVATE KEY-----"));
    }

    @Test
    void configFileAllowListExcludesSensitiveAndNonConfigFiles() {
        assertTrue(SecretScanner.isSecretScanConfig("application.properties"));
        assertTrue(SecretScanner.isSecretScanConfig("config/application.yml"));
        assertTrue(SecretScanner.isSecretScanConfig("deploy/config.yaml"));
        assertTrue(SecretScanner.isSecretScanConfig(".env.example"));
        assertTrue(SecretScanner.isSecretScanConfig(".env.sample"));
        assertTrue(SecretScanner.isSecretScanConfig("settings.json"));
        assertFalse(SecretScanner.isSecretScanConfig(".env"));
        assertFalse(SecretScanner.isSecretScanConfig(".env.local"));
        assertFalse(SecretScanner.isSecretScanConfig("private.pem"));
        assertFalse(SecretScanner.isSecretScanConfig("README.md"));
        assertFalse(SecretScanner.isSecretScanConfig("src/A.java"));
        assertFalse(SecretScanner.isSecretScanConfig(null));
    }

    @Test
    void masksShortAndNormalValues() {
        assertEquals("****", SecretScanner.maskValue("abcd", 120));
        assertEquals("****", SecretScanner.maskValue("abc", 120));
        assertEquals("ab***yz", SecretScanner.maskValue("abcdefghijklmnopqrstuvwxyz", 120));
        assertEquals("ab***y", SecretScanner.maskValue("abcdefghijklmnopqrstuvwxyz", 6));
        assertEquals("****", SecretScanner.maskValue("", 120));
    }

    @Test
    void enforcesFindingCapsAndHonestTruncationFlag() {
        AppProperties.Secret cfg = new AppProperties.Secret();
        cfg.setMaxFindings(2);
        cfg.setMaxFindingsPerFile(2);
        String props = "password=FirstFake1234\npassword=SecondFake1234\npassword=ThirdFake1234\n";
        SecretScanner.ScanResult result = scanner.scan(
                List.of(new SecretScanner.ScanFile("a.properties", props)), 0, cfg);
        assertEquals(2, result.findings().size());
        assertTrue(result.truncated());
        SecretScanner.validateConfig(cfg);
    }

    @Test
    void rejectsInvalidConfigRanges() {
        AppProperties.Secret cfg = new AppProperties.Secret();
        cfg.setMaxFindings(0);
        assertThrows(IllegalStateException.class, () -> SecretScanner.validateConfig(cfg));
        AppProperties.Secret cfg2 = new AppProperties.Secret();
        cfg2.setMaxFindingsPerFile(1000);
        assertThrows(IllegalStateException.class, () -> SecretScanner.validateConfig(cfg2));
    }
}
