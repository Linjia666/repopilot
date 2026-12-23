package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.javaparser.ParserConfiguration;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.model.dto.PatchEditItem;
import com.lin.repopilot.model.dto.PatchValidationItem;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PatchEditValidatorTest {

    private static final String A_JAVA = "package a;\n\npublic class A {\n    int x = 1;\n}\n";

    private AppProperties.Patch cfg;
    private PatchEditValidator validator;

    @BeforeEach
    void setUp() {
        cfg = new AppProperties().getPatch();
        validator = new PatchEditValidator();
    }

    @Test
    void acceptsUniqueExactEditAndReturnsModifiedFile() {
        Map<String, String> allowed = Map.of("src/A.java", A_JAVA);
        PatchEditValidator.ValidationResult result = validate(allowed, Map.of(), edit(0, "src/A.java",
                "    int x = 1;", "    int x = 2;", "修正默认值"));

        assertEquals(1, result.accepted().size());
        assertEquals(1, result.items().size());
        PatchValidationItem item = result.items().get(0);
        assertEquals("ACCEPTED", item.status());
        assertEquals("src/A.java", item.file());
        assertEquals(4, item.matchStartLine());
        assertEquals(4, item.matchEndLine());
        assertEquals(1, result.fileChanges().size());
        assertEquals("src/A.java", result.fileChanges().get(0).path());
        assertTrue(result.fileChanges().get(0).modifiedContent().contains("int x = 2;"));
    }

    @Test
    void rejectsSnippetNotFoundAndMultipleOccurrences() {
        Map<String, String> allowed = Map.of("src/A.java", A_JAVA);
        PatchEditValidator.ValidationResult missing = validate(allowed, Map.of(),
                edit(0, "src/A.java", "int x = 99;", "int x = 2;", "r"));
        assertEquals(0, missing.accepted().size());
        assertTrue(missing.items().get(0).reason().contains("未找到"), missing.items().get(0).reason());

        Map<String, String> duplicates = Map.of("src/A.java",
                "package a;\nclass A {\n    int x = 1;\n    int x = 1;\n}\n");
        PatchEditValidator.ValidationResult multiple = validate(duplicates, Map.of(),
                edit(0, "src/A.java", "int x = 1;", "int x = 2;", "r"));
        assertEquals(0, multiple.accepted().size());
        assertTrue(multiple.items().get(0).reason().contains("出现 2 次"), multiple.items().get(0).reason());

        // Overlapping occurrences are counted: "aa" occurs at positions 0, 1 and 2 in "aaaa".
        Map<String, String> overlapping = Map.of("src/A.java", "package a;\nclass A { String s = \"aaaa\"; }\n");
        PatchEditValidator.ValidationResult overlapResult = validate(overlapping, Map.of(),
                edit(0, "src/A.java", "aa", "bb", "r"));
        assertEquals(0, overlapResult.accepted().size());
        assertTrue(overlapResult.items().get(0).reason().contains("3 次"), overlapResult.items().get(0).reason());
    }

    @Test
    void rejectsEmptyBlankIdenticalReplacementAndBlankRationale() {
        Map<String, String> allowed = Map.of("src/A.java", A_JAVA);
        assertRejectReason(allowed, edit(0, "src/A.java", "int x = 1;", " ", "r"), "replacementSnippet 不能为空白");
        assertRejectReason(allowed, edit(0, "src/A.java", "int x = 1;", "", "r"), "replacementSnippet 不能为空");
        assertRejectReason(allowed, edit(0, "src/A.java", "int x = 1;", "int x = 1;", "r"),
                "replacementSnippet 与 originalSnippet 相同");
        assertRejectReason(allowed, edit(0, "src/A.java", "int x = 1;", "int x = 2;", "  "), "缺少 rationale");
        assertRejectReason(allowed, edit(0, "src/A.java", "", "int x = 2;", "r"), "originalSnippet 不能为空");
    }

    @Test
    void rejectsSensitivePathTraversalKnownReasonAndFilesOutsideEvidence() {
        Map<String, String> allowed = Map.of("src/A.java", A_JAVA);
        assertRejectReason(allowed, edit(0, "../A.java", "int x = 1;", "int x = 2;", "r"), "文件路径不合法");
        assertRejectReason(allowed, edit(0, ".env", "x", "y", "r"), "敏感文件不可修改");
        assertRejectReason(allowed, edit(0, "config/server.pem", "x", "y", "r"), "敏感文件不可修改");
        Map<String, String> known = Map.of("src/B.java", "文件不在该快照索引中");
        PatchEditValidator.ValidationResult knownResult = validator.validate(allowed, known,
                List.of(edit(0, "src/B.java", "int x = 1;", "int x = 2;", "r")), Map.of(), cfg,
                ParserConfiguration.LanguageLevel.JAVA_21);
        assertTrue(knownResult.items().get(0).reason().contains("不在该快照索引中"));
        assertRejectReason(allowed, edit(0, "src/Other.java", "int x = 1;", "int x = 2;", "r"),
                "不在有效证据涉及");
    }

    @Test
    void enforcesMaxFilesMaxEditsPerFileAndSubmittedCap() {
        String content = "package a;\nclass A {\n    int a = 1;\n    int b = 2;\n    int c = 3;\n    int d = 4;\n}\n";
        Map<String, String> allowed = new LinkedHashMap<>();
        allowed.put("src/A.java", content);
        allowed.put("src/B.java", content.replace("class A", "class B"));
        allowed.put("src/C.java", content.replace("class A", "class C"));
        allowed.put("src/D.java", content.replace("class A", "class D"));
        List<PatchEditItem> fourFiles = List.of(
                edit(0, "src/A.java", "int a = 1;", "int a = 10;", "r"),
                edit(1, "src/B.java", "int a = 1;", "int a = 10;", "r"),
                edit(2, "src/C.java", "int a = 1;", "int a = 10;", "r"),
                edit(3, "src/D.java", "int a = 1;", "int a = 10;", "r"));
        PatchEditValidator.ValidationResult filesResult = validate(allowed, Map.of(), fourFiles);
        assertEquals(3, filesResult.accepted().size());
        assertTrue(filesResult.items().get(3).reason().contains("超过单次最多 3 个文件上限"),
                filesResult.items().get(3).reason());

        Map<String, String> singleFile = Map.of("src/A.java", content);
        List<PatchEditItem> fourEdits = List.of(
                edit(0, "src/A.java", "int a = 1;", "int a = 10;", "r"),
                edit(1, "src/A.java", "int b = 2;", "int b = 20;", "r"),
                edit(2, "src/A.java", "int c = 3;", "int c = 30;", "r"),
                edit(3, "src/A.java", "int d = 4;", "int d = 40;", "r"));
        PatchEditValidator.ValidationResult editsResult = validate(singleFile, Map.of(), fourEdits);
        assertEquals(3, editsResult.accepted().size());
        assertTrue(editsResult.items().get(3).reason().contains("超过单文件最多 3 处编辑上限"),
                editsResult.items().get(3).reason());
        assertTrue(editsResult.fileChanges().get(0).modifiedContent().contains("int d = 4;"));
        assertFalse(editsResult.fileChanges().get(0).modifiedContent().contains("int d = 40;"));

        cfg.setMaxSubmittedEdits(2);
        List<PatchEditItem> overSubmitted = List.of(
                edit(0, "src/A.java", "int a = 1;", "int a = 10;", "r"),
                edit(1, "src/A.java", "int b = 2;", "int b = 20;", "r"),
                edit(2, "src/A.java", "int c = 3;", "int c = 30;", "r"));
        PatchEditValidator.ValidationResult capResult = validate(singleFile, Map.of(), overSubmitted);
        assertEquals(2, capResult.accepted().size());
        assertTrue(capResult.items().get(2).reason().contains("超过单次最多提交 2 条编辑上限"),
                capResult.items().get(2).reason());
    }

    @Test
    void rejectsParseFailureAndKeepsPreviousAcceptedState() {
        Map<String, String> allowed = Map.of("src/A.java", A_JAVA);
        List<PatchEditItem> edits = List.of(
                edit(0, "src/A.java", "int x = 1;", "int x = ;", "破坏语法"),
                edit(1, "src/A.java", "int x = 1;", "int x = 2;", "修正默认值"));
        PatchEditValidator.ValidationResult result = validate(allowed, Map.of(), edits);
        assertEquals(1, result.accepted().size());
        assertEquals(0, result.items().get(0).index());
        assertEquals("REJECTED", result.items().get(0).status());
        assertTrue(result.items().get(0).reason().contains("JavaParser 解析失败"), result.items().get(0).reason());
        assertTrue(result.fileChanges().get(0).modifiedContent().contains("int x = 2;"));
        assertFalse(result.fileChanges().get(0).modifiedContent().contains("int x = ;"));
    }

    @Test
    void rejectsEditsWhenOriginalFileDoesNotParse() {
        Map<String, String> allowed = Map.of("src/A.java", "package a;\nclass A { int x = ; }\n");
        PatchEditValidator.ValidationResult result = validate(allowed, Map.of(),
                edit(0, "src/A.java", "int x = ;", "int x = 1;", "r"));
        assertEquals(0, result.accepted().size());
        assertTrue(result.items().get(0).reason().contains("原文件无法通过 JavaParser 解析"),
                result.items().get(0).reason());
    }

    @Test
    void rejectsSequentialConflictAfterEarlierEdit() {
        Map<String, String> allowed = Map.of("src/A.java", A_JAVA);
        List<PatchEditItem> edits = List.of(
                edit(0, "src/A.java", "int x = 1;", "int x = 2;", "r1"),
                edit(1, "src/A.java", "int x = 1;", "int x = 3;", "r2"));
        PatchEditValidator.ValidationResult result = validate(allowed, Map.of(), edits);
        assertEquals(1, result.accepted().size());
        assertEquals("REJECTED", result.items().get(1).status());
        assertTrue(result.items().get(1).reason().contains("前序编辑后已不存在"), result.items().get(1).reason());
    }

    @Test
    void rejectsMalformedItemFromStructuralErrorsAndOversizedSnippet() {
        Map<String, String> allowed = Map.of("src/A.java", A_JAVA);
        PatchEditValidator.ValidationResult structural = validator.validate(allowed, Map.of(),
                List.of(new PatchEditItem(0, "src/A.java", null, null, null)),
                Map.of(0, "edits[0].originalSnippet 必须是字符串"), cfg,
                ParserConfiguration.LanguageLevel.JAVA_21);
        assertEquals(0, structural.accepted().size());
        assertTrue(structural.items().get(0).reason().contains("必须是字符串"));

        cfg.setMaxSnippetChars(10);
        assertRejectReason(allowed, edit(0, "src/A.java", "    int x = 1;", "    int x = 2;", "r"),
                "超过 10 字符上限");
    }

    private void assertRejectReason(Map<String, String> allowed, PatchEditItem edit, String expected) {
        PatchEditValidator.ValidationResult result = validate(allowed, Map.of(), List.of(edit));
        assertEquals(0, result.accepted().size(), "edit should be rejected: " + edit);
        assertTrue(result.items().get(0).reason().contains(expected),
                "reason was: " + result.items().get(0).reason());
    }

    private PatchEditValidator.ValidationResult validate(Map<String, String> allowed,
                                                         Map<String, String> knownReasons,
                                                         List<PatchEditItem> edits) {
        return validator.validate(allowed, knownReasons, edits, Map.of(), cfg,
                ParserConfiguration.LanguageLevel.JAVA_21);
    }

    private PatchEditValidator.ValidationResult validate(Map<String, String> allowed,
                                                         Map<String, String> knownReasons,
                                                         PatchEditItem edit) {
        return validate(allowed, knownReasons, List.of(edit));
    }

    private static PatchEditItem edit(int index, String file, String original, String replacement, String rationale) {
        return new PatchEditItem(index, file, original, replacement, rationale);
    }
}
