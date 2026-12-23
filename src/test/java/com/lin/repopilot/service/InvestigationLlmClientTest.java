package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.config.AppProperties;
import org.junit.jupiter.api.Test;

class InvestigationLlmClientTest {

    @Test
    void acceptsValidConfiguration() {
        AppProperties props = new AppProperties();
        assertDoesNotThrow(() -> InvestigationLlmClient.validateConfig(props.getInvestigation()));

        AppProperties.Investigation cfg = new AppProperties.Investigation();
        cfg.setModel("glm-4-flash");
        cfg.setBaseUrl("https://open.bigmodel.cn/api/paas/v4");
        cfg.setTemperature(0.3);
        cfg.setRequestTimeoutSeconds(60);
        cfg.setMaxRetries(0);
        cfg.setMaxSteps(10);
        cfg.setMaxDurationSeconds(120);
        cfg.setMaxToolCallsPerStep(3);
        cfg.setMaxToolResultChars(4000);
        cfg.setMaxQuestionChars(2000);
        cfg.setMaxEvidenceItems(12);
        assertDoesNotThrow(() -> InvestigationLlmClient.validateConfig(cfg));
    }

    @Test
    void rejectsInvalidConfigurationValues() {
        AppProperties.Investigation blankModel = new AppProperties.Investigation();
        blankModel.setModel(" ");
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(blankModel)).getMessage()
                .contains("repopilot.investigation.model"));

        AppProperties.Investigation httpUrl = new AppProperties.Investigation();
        httpUrl.setBaseUrl("http://open.bigmodel.cn/api/paas/v4");
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(httpUrl)).getMessage()
                .contains("base-url"));

        AppProperties.Investigation badTemp = new AppProperties.Investigation();
        badTemp.setTemperature(2.5);
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(badTemp)).getMessage()
                .contains("temperature"));

        AppProperties.Investigation badSteps = new AppProperties.Investigation();
        badSteps.setMaxSteps(0);
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(badSteps)).getMessage()
                .contains("max-steps"));

        AppProperties.Investigation badEvidence = new AppProperties.Investigation();
        badEvidence.setMaxEvidenceItems(0);
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(badEvidence)).getMessage()
                .contains("max-evidence-items"));

        AppProperties.Investigation badPool = new AppProperties.Investigation();
        badPool.setCorePoolSize(2);
        badPool.setMaxPoolSize(1);
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(badPool)).getMessage().contains("线程池"));

        AppProperties.Investigation tooLongQuestion = new AppProperties.Investigation();
        tooLongQuestion.setMaxQuestionChars(2001);
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(tooLongQuestion)).getMessage()
                .contains("max-question-chars"));

        AppProperties.Investigation tooLongModel = new AppProperties.Investigation();
        tooLongModel.setModel("m".repeat(101));
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InvestigationLlmClient.validateConfig(tooLongModel)).getMessage()
                .contains("model"));
    }

    @Test
    void missingApiKeyDoesNotFailStartupButBlocksChat() {
        AppProperties props = new AppProperties();
        InvestigationLlmClient client = new InvestigationLlmClient(props);
        assertDoesNotThrow(client::init);
        assertFalse(client.isConfigured());
        assertEquals("glm-4-flash", client.modelName());
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client.chat(null));
        assertTrue(error.getMessage().contains("BIGMODEL_API_KEY"));
    }

    @Test
    void sanitizeRemovesKeyAndBoundsLength() {
        AppProperties props = new AppProperties();
        props.getInvestigation().setApiKey("sk-secret-123");
        InvestigationLlmClient client = new InvestigationLlmClient(props);
        assertEquals("failed with ****", client.sanitize("failed with sk-secret-123"));
        assertEquals("a b", client.sanitize("a\nb"));
        assertEquals(500, client.sanitize("x".repeat(800)).length());
        assertEquals("", client.sanitize(null));
    }

    @Test
    void initWithApiKeyBuildsClientWithoutNetworkCall() {
        AppProperties props = new AppProperties();
        props.getInvestigation().setApiKey("sk-test");
        InvestigationLlmClient client = new InvestigationLlmClient(props);
        assertDoesNotThrow(client::init);
        assertTrue(client.isConfigured());
        assertEquals("glm-4-flash", client.modelName());
    }
}
