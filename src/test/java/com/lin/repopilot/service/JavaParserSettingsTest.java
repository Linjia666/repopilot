package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.config.AppProperties;
import org.junit.jupiter.api.Test;

class JavaParserSettingsTest {

    @Test
    void parsesConfiguredLanguageLevelCaseInsensitively() {
        AppProperties properties = new AppProperties();
        properties.getIndex().setLanguageLevel("java_21");
        assertEquals("JAVA_21", new JavaParserSettings(properties).languageLevel().name());
        assertEquals("JAVA_17", JavaParserSettings.parse("JAVA_17").name());
    }

    @Test
    void rejectsBlankOrUnknownLanguageLevel() {
        assertThrows(IllegalStateException.class, () -> JavaParserSettings.parse(" "));
        assertThrows(IllegalStateException.class, () -> JavaParserSettings.parse(null));
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> JavaParserSettings.parse("JAVA_99"));
        assertTrue(error.getMessage().contains("repopilot.index.language-level"));
    }
}
