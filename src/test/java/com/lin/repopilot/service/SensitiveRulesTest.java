package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SensitiveRulesTest {

    @Test
    void marksSensitiveFiles() {
        assertTrue(SensitiveRules.isSensitive(".env"));
        assertTrue(SensitiveRules.isSensitive(".env.local"));
        assertTrue(SensitiveRules.isSensitive(".env.production"));
        assertTrue(SensitiveRules.isSensitive("server.pem"));
        assertTrue(SensitiveRules.isSensitive("private.key"));
        assertTrue(SensitiveRules.isSensitive("id_rsa"));
        assertTrue(SensitiveRules.isSensitive("id_ed25519"));
        assertTrue(SensitiveRules.isSensitive("id_rsa_backup"));
        assertTrue(SensitiveRules.isSensitive("ID_RSA"));
        assertTrue(SensitiveRules.isSensitive(".git-credentials"));
    }

    @Test
    void doesNotMarkExamples() {
        assertFalse(SensitiveRules.isSensitive(".env.example"));
        assertFalse(SensitiveRules.isSensitive(".env.sample"));
        assertFalse(SensitiveRules.isSensitive("README.md"));
        assertFalse(SensitiveRules.isSensitive("application.properties"));
    }
}
