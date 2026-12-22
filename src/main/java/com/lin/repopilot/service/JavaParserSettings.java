package com.lin.repopilot.service;

import com.github.javaparser.ParserConfiguration;
import com.lin.repopilot.config.AppProperties;
import java.util.Locale;
import org.springframework.stereotype.Component;

@Component
public class JavaParserSettings {

    private final ParserConfiguration.LanguageLevel languageLevel;

    public JavaParserSettings(AppProperties properties) {
        this.languageLevel = parse(properties.getIndex().getLanguageLevel());
    }

    public static ParserConfiguration.LanguageLevel parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("repopilot.index.language-level 不能为空");
        }
        try {
            return ParserConfiguration.LanguageLevel.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("repopilot.index.language-level 非法: " + raw
                    + "（合法值示例: JAVA_8、JAVA_17、JAVA_21；完整取值见 JavaParser LanguageLevel 枚举）");
        }
    }

    public ParserConfiguration.LanguageLevel languageLevel() {
        return languageLevel;
    }
}
