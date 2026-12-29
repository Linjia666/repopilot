package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.model.dto.PatchEditItem;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PatchEditValidatorPhase15Test {

    private static final String PATH = "src/main/java/a/A.java";
    private static final String SOURCE = "package a;\npublic class A {\n    void f() {\n        old();\n    }\n"
            + "    void old() {}\n}\n";
    private static final String ORIGINAL = "    void f() {\n        old();\n    }";
    private static final String WITH_INDEXED = "    void f() {\n        old();\n        indexedMethod();\n    }";
    private static final String WITH_HALLUCINATED = "    void f() {\n        old();\n        isCreditProcessed();\n    }";

    @Test
    void oldSixArgValidateKeepsOriginalBehaviourWithoutSymbolCheck() {
        PatchEditValidator validator = new PatchEditValidator();
        PatchEditValidator.ValidationResult result = validator.validate(Map.of(PATH, SOURCE), Map.of(),
                List.of(new PatchEditItem(0, PATH, ORIGINAL, WITH_HALLUCINATED, "fix")), Map.of(),
                new AppProperties().getPatch(), com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_17);
        assertEquals(1, result.accepted().size());
    }

    @Test
    void overloadRejectsHallucinatedMethod() {
        PatchSymbolValidator symbols = symbolValidator();
        PatchEditValidator.ValidationResult result = new PatchEditValidator().validate(Map.of(PATH, SOURCE), Map.of(),
                List.of(new PatchEditItem(0, PATH, ORIGINAL, WITH_HALLUCINATED, "fix")), Map.of(),
                new AppProperties().getPatch(), com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_17,
                18L, symbols);
        assertTrue(result.accepted().isEmpty());
        assertTrue(result.items().get(0).reason().contains("isCreditProcessed"));
    }

    @Test
    void overloadAcceptsMethodFoundInIndex() {
        CodeSymbolMapper symbolMapper = mock(CodeSymbolMapper.class);
        when(symbolMapper.countCallableByName(18L, "indexedMethod")).thenReturn(1L);
        PatchSymbolValidator symbols = new PatchSymbolValidator(symbolMapper, mock(CallEdgeMapper.class),
                new JavaParserSettings(new AppProperties()));
        PatchEditValidator.ValidationResult result = new PatchEditValidator().validate(Map.of(PATH, SOURCE), Map.of(),
                List.of(new PatchEditItem(0, PATH, ORIGINAL, WITH_INDEXED, "fix")), Map.of(),
                new AppProperties().getPatch(), com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_17,
                18L, symbols);
        assertEquals(1, result.accepted().size());
    }

    private static PatchSymbolValidator symbolValidator() {
        return new PatchSymbolValidator(mock(CodeSymbolMapper.class), mock(CallEdgeMapper.class),
                new JavaParserSettings(new AppProperties()));
    }
}
