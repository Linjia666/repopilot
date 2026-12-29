package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PatchSymbolValidatorTest {

    private static final long JOB_ID = 18L;
    private static final String BASE = "package a;\npublic class A {\n    void f() {\n        old();\n    }\n"
            + "    void old() {}\n}\n";

    private CodeSymbolMapper symbolMapper;
    private CallEdgeMapper callEdgeMapper;
    private PatchSymbolValidator validator;

    @BeforeEach
    void setUp() {
        symbolMapper = mock(CodeSymbolMapper.class);
        callEdgeMapper = mock(CallEdgeMapper.class);
        validator = new PatchSymbolValidator(symbolMapper, callEdgeMapper,
                new JavaParserSettings(new AppProperties()));
    }

    @Test
    void acceptsMethodDeclaredInTheEditedFile() {
        String edited = BASE.replace("void old() {}", "void old() {}\n    void helper() {}\n    void g() { helper(); }");
        // helper() is new relative to BASE but declared in the edited compilation unit.
        List<String> reasons = validator.validate(BASE, edited, JOB_ID);
        assertTrue(reasons.isEmpty(), reasons.toString());
    }

    @Test
    void acceptsMethodPresentInProjectIndex() {
        when(symbolMapper.countCallableByName(JOB_ID, "indexedMethod")).thenReturn(1L);
        String edited = BASE.replace("old();", "old();\n        indexedMethod();");
        assertTrue(validator.validate(BASE, edited, JOB_ID).isEmpty());
    }

    @Test
    void acceptsJreMethodAndConstructorViaReflection() {
        String edited = BASE.replace("old();", "old();\n        Math.max(1, 2);\n        Object o = new java.util.ArrayList<>();");
        List<String> reasons = validator.validate(BASE, edited, JOB_ID);
        assertTrue(reasons.isEmpty(), reasons.toString());
    }

    @Test
    void acceptsMethodSeenInBaselineCallGraph() {
        when(callEdgeMapper.countByJobAndCalleeName(JOB_ID, "externalCall")).thenReturn(1L);
        String edited = BASE.replace("old();", "old();\n        externalCall();");
        assertTrue(validator.validate(BASE, edited, JOB_ID).isEmpty());
    }

    @Test
    void rejectsHallucinatedMethodAndType() {
        String edited = BASE.replace("old();", "old();\n        isCreditProcessed(\"n\");\n        new FakeThing();");
        List<String> reasons = validator.validate(BASE, edited, JOB_ID);
        assertFalse(reasons.isEmpty());
        assertTrue(reasons.stream().anyMatch(r -> r.contains("isCreditProcessed")));
        assertTrue(reasons.stream().anyMatch(r -> r.contains("FakeThing")));
    }

    @Test
    void ignoresCallsAlreadyPresentBeforeTheEdit() {
        // BASE already contains old(); no new call names -> accepted even when mocks return zero.
        String edited = BASE.replace("void old() {}", "void old() {}\n    int x = 1;");
        assertTrue(validator.validate(BASE, edited, JOB_ID).isEmpty());
    }

    @Test
    void rejectsNewCallWithSameNameAsExistingJreCallButUnresolvableReceiver() {
        String base = "package a;\npublic class A {\n    void f() {\n        String s = \"a\";\n"
                + "        int n = s.length();\n    }\n}\n";
        String edited = base.replace("int n = s.length();",
                "int n = s.length();\n        int m = unknownThing.length();");

        List<String> reasons = validator.validate(base, edited, JOB_ID);

        assertEquals(1, reasons.size(), reasons.toString());
        assertTrue(reasons.get(0).contains("length"));
    }

    @Test
    void rejectsReplacementCallWithSameNameButUnresolvableReceiver() {
        String base = "package a;\npublic class A {\n    void f() {\n        String s = \"a\";\n"
                + "        int n = s.length();\n    }\n}\n";
        String edited = base.replace("s.length()", "unknownThing.length()");

        List<String> reasons = validator.validate(base, edited, JOB_ID);

        assertEquals(1, reasons.size(), reasons.toString());
        assertTrue(reasons.get(0).contains("length"));
    }

    @Test
    void rejectsEditsAddingMoreThanThirtyNewCalls() {
        StringBuilder calls = new StringBuilder("old();\n");
        for (int i = 0; i < 31; i++) {
            calls.append("        fake").append(i).append("();\n");
        }
        String edited = BASE.replace("old();", calls.toString());
        List<String> reasons = validator.validate(BASE, edited, JOB_ID);
        assertEquals(1, reasons.size());
        assertTrue(reasons.get(0).contains("30"));
    }
}
