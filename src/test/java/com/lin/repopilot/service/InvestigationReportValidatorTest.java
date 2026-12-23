package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.model.dto.CallEdgeLineView;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.ReportEvidenceItem;
import com.lin.repopilot.model.dto.SourceLineView;
import com.lin.repopilot.model.dto.SourceView;
import com.lin.repopilot.model.entity.IndexedFile;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InvestigationReportValidatorTest {

    private IndexedFileMapper indexedFileMapper;
    private CallEdgeMapper callEdgeMapper;
    private SourceService sourceService;
    private InvestigationReportValidator validator;
    private SourceReadTracker tracker;

    @BeforeEach
    void setUp() {
        indexedFileMapper = mock(IndexedFileMapper.class);
        callEdgeMapper = mock(CallEdgeMapper.class);
        sourceService = mock(SourceService.class);
        validator = new InvestigationReportValidator(new ObjectMapper(), indexedFileMapper, callEdgeMapper, sourceService);
        tracker = new SourceReadTracker();
    }

    @Test
    void rejectsNonJsonAndMissingFields() {
        InvestigationReportValidator.ValidationOutcome notJson = validator.validate("I think the bug is...", 6L, 3L, 12, tracker);
        assertFalse(notJson.valid());
        assertTrue(notJson.errorMessage().contains("JSON"));

        InvestigationReportValidator.ValidationOutcome missing = validator.validate(
                "{\"problemRestatement\":\"p\",\"evidence\":[]}", 6L, 3L, 12, tracker);
        assertFalse(missing.valid());
        assertTrue(missing.errorMessage().contains("rootCauseHypotheses"));

        InvestigationReportValidator.ValidationOutcome badConfidence = validator.validate(
                report("[{\"file\":\"src/A.java\",\"startLine\":1,\"endLine\":2,\"note\":\"n\"}]", "VERY_HIGH"),
                6L, 3L, 12, tracker);
        assertFalse(badConfidence.valid());
        assertTrue(badConfidence.errorMessage().contains("confidence"));

        InvestigationReportValidator.ValidationOutcome missingNote = validator.validate(
                report("[{\"file\":\"src/A.java\",\"startLine\":1,\"endLine\":2}]", "HIGH"), 6L, 3L, 12, tracker);
        assertFalse(missingNote.valid());
        assertTrue(missingNote.errorMessage().contains("note"));
    }

    @Test
    void acceptsValidReportInsideCodeFences() {
        stubReadableFile("src/A.java", 40L, 10, 20);
        when(callEdgeMapper.findByFileAndLineRange(3L, 40L, 10, 20))
                .thenReturn(List.of(new CallEdgeLineView(12, "twice", "RESOLVED")));
        String raw = "```json\n" + report("""
                [{"file":"src/A.java","startLine":10,"endLine":20,"note":"shows the bug",
                  "callEdge":{"callLine":12,"caller":"A.foo","callee":"twice","resolution":"RESOLVED"}}]
                """, "HIGH") + "\n```";
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(raw, 6L, 3L, 12, tracker);
        assertTrue(outcome.valid(), outcome.errorMessage());
        InvestigationReport report = outcome.report();
        assertEquals("HIGH", report.confidence());
        assertFalse(report.confidenceAdjusted());
        assertEquals(1, report.evidenceSummary().submitted());
        assertEquals(1, report.evidenceSummary().valid());
        assertEquals(0, report.evidenceSummary().rejected());
        assertEquals(0, report.unresolvedEvidenceCount());
        ReportEvidenceItem item = report.evidence().get(0);
        assertEquals("src/A.java", item.file());
        assertEquals("RESOLVED", item.callEdge().resolution());
        assertFalse(item.unresolved());
        assertTrue(report.warnings().isEmpty());
    }

    @Test
    void sensitiveFileIsRejectedBeforeAnyIndexLookupOrRead() {
        String raw = report("[{\"file\":\".env\",\"startLine\":1,\"endLine\":1,\"note\":\"secret\"}]", "HIGH");
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(raw, 6L, 3L, 12, tracker);
        assertTrue(outcome.valid());
        assertEquals(0, outcome.report().evidenceSummary().valid());
        assertEquals(1, outcome.report().evidenceSummary().rejected());
        assertTrue(outcome.report().rejectedEvidence().get(0).reasons().get(0).contains("敏感文件"));
        verify(indexedFileMapper, never()).findByJobIdAndPath(anyLong(), any());
        verify(sourceService, never()).getSource(anyLong(), any(), any(), any());
    }

    @Test
    void invalidPathAndUnknownFileAreRejected() {
        when(indexedFileMapper.findByJobIdAndPath(3L, "src/Missing.java")).thenReturn(null);
        String evidence = """
                [{"file":"../etc/passwd","startLine":1,"endLine":1,"note":"a"},
                 {"file":"src/Missing.java","startLine":1,"endLine":1,"note":"b"}]
                """;
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(report(evidence, "HIGH"), 6L, 3L, 12, tracker);
        assertTrue(outcome.valid());
        assertEquals(2, outcome.report().rejectedEvidence().size());
        assertTrue(outcome.report().rejectedEvidence().get(0).reasons().get(0).contains("路径不合法"));
        assertTrue(outcome.report().rejectedEvidence().get(1).reasons().get(0).contains("不在该快照当前索引中"));
        verify(sourceService, never()).getSource(anyLong(), any(), any(), any());
    }

    @Test
    void lineRangeViolationsAndSourceErrorsRejectEvidence() {
        when(indexedFileMapper.findByJobIdAndPath(3L, "src/A.java")).thenReturn(indexedFile(40L));
        String badRange = report("""
                [{"file":"src/A.java","startLine":0,"endLine":5,"note":"a"},
                 {"file":"src/A.java","startLine":1,"endLine":202,"note":"b"}]
                """, "HIGH");
        InvestigationReportValidator.ValidationOutcome rangeOutcome = validator.validate(badRange, 6L, 3L, 12, tracker);
        assertEquals(2, rangeOutcome.report().rejectedEvidence().size());
        assertTrue(rangeOutcome.report().rejectedEvidence().get(0).reasons().get(0).contains("行号范围不合法"));
        assertTrue(rangeOutcome.report().rejectedEvidence().get(1).reasons().get(0).contains("200 行上限"));
        verify(sourceService, never()).getSource(anyLong(), any(), any(), any());

        when(sourceService.getSource(6L, "src/A.java", 50, 60))
                .thenThrow(new BizException(ErrorCode.INVALID_PARAMETER, "startLine 超出文件总行数（10）"));
        InvestigationReportValidator.ValidationOutcome sourceOutcome = validator.validate(
                report("[{\"file\":\"src/A.java\",\"startLine\":50,\"endLine\":60,\"note\":\"a\"}]", "HIGH"),
                6L, 3L, 12, tracker);
        assertEquals(1, sourceOutcome.report().rejectedEvidence().size());
        assertTrue(sourceOutcome.report().rejectedEvidence().get(0).reasons().get(0).contains("源码读取校验失败"));
    }

    @Test
    void endLineBeyondFileTotalLinesIsRejected() {
        when(indexedFileMapper.findByJobIdAndPath(3L, "src/A.java")).thenReturn(indexedFile(40L));
        when(sourceService.getSource(6L, "src/A.java", 90, 105)).thenReturn(
                new SourceView(6L, "sha", "src/A.java", "JAVA", 90, 100, 100, List.of()));

        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(
                report("[{\"file\":\"src/A.java\",\"startLine\":90,\"endLine\":105,\"note\":\"a\"}]", "HIGH"),
                6L, 3L, 12, tracker);

        assertTrue(outcome.valid());
        assertEquals(0, outcome.report().evidenceSummary().valid());
        assertEquals(1, outcome.report().rejectedEvidence().size());
        assertTrue(outcome.report().rejectedEvidence().get(0).reasons().get(0).contains("超出文件总行数"));
        assertEquals("LOW", outcome.report().confidence());
    }

    @Test
    void unresolvedCallEdgeCannotBeCitedAsResolved() {
        stubEvidenceContext(List.of(new CallEdgeLineView(12, "twice", "UNRESOLVED")));
        String raw = report("""
                [{"file":"src/A.java","startLine":10,"endLine":20,"note":"call",
                  "callEdge":{"callLine":12,"caller":"A.foo","callee":"twice","resolution":"RESOLVED"}}]
                """, "HIGH");
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(raw, 6L, 3L, 12, tracker);
        assertTrue(outcome.valid());
        assertEquals(0, outcome.report().evidenceSummary().valid());
        assertEquals(1, outcome.report().rejectedEvidence().size());
        assertTrue(outcome.report().rejectedEvidence().get(0).reasons().get(0).contains("UNRESOLVED"));
        assertEquals("LOW", outcome.report().confidence());
    }

    @Test
    void unresolvedCallEdgeExplicitlyDeclaredIsKeptAndAnnotated() {
        stubEvidenceContext(List.of(new CallEdgeLineView(12, "twice", "UNRESOLVED")));
        String raw = report("""
                [{"file":"src/A.java","startLine":10,"endLine":20,"note":"call",
                  "callEdge":{"callLine":12,"caller":"A.foo","callee":"twice","resolution":"UNRESOLVED"}}]
                """, "HIGH");
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(raw, 6L, 3L, 12, tracker);
        assertTrue(outcome.valid());
        InvestigationReport report = outcome.report();
        assertEquals(1, report.evidenceSummary().valid());
        assertEquals(1, report.unresolvedEvidenceCount());
        ReportEvidenceItem item = report.evidence().get(0);
        assertTrue(item.unresolved());
        assertEquals("UNRESOLVED", item.callEdge().resolution());
        assertEquals(1, item.unresolvedCallEdges().size());
        assertEquals("twice", item.unresolvedCallEdges().get(0).calleeName());
        assertEquals(12, item.unresolvedCallEdges().get(0).callLine());
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("未解析（UNRESOLVED）")));
        // confidence stays HIGH because the item itself is valid; unresolved count flags the uncertainty
        assertEquals("HIGH", report.confidence());
    }

    @Test
    void unresolvedEdgeInsideRangeWithoutDeclarationIsAutoAnnotated() {
        stubEvidenceContext(List.of(new CallEdgeLineView(12, "twice", "UNRESOLVED"),
                new CallEdgeLineView(14, "helper", "RESOLVED")));
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(
                report("[{\"file\":\"src/A.java\",\"startLine\":10,\"endLine\":20,\"note\":\"snippet\"}]", "HIGH"),
                6L, 3L, 12, tracker);
        assertTrue(outcome.valid());
        InvestigationReport report = outcome.report();
        assertEquals(1, report.evidenceSummary().valid());
        assertEquals(1, report.unresolvedEvidenceCount());
        ReportEvidenceItem item = report.evidence().get(0);
        assertTrue(item.unresolved());
        assertEquals(1, item.unresolvedCallEdges().size());
        assertEquals("twice", item.unresolvedCallEdges().get(0).calleeName());
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("存在未解析调用边")));
    }

    @Test
    void acceptsQualifiedCalleeNameForResolvedEdge() {
        stubEvidenceContext(List.of(new CallEdgeLineView(12, "twice", "RESOLVED")));
        String raw = report("""
                [{"file":"src/A.java","startLine":10,"endLine":20,"note":"call",
                  "callEdge":{"callLine":12,"caller":"A.foo","callee":"com.demo.A.twice","resolution":"RESOLVED"}}]
                """, "HIGH");
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(raw, 6L, 3L, 12, tracker);
        assertTrue(outcome.valid());
        assertEquals(1, outcome.report().evidenceSummary().valid());
        assertEquals("RESOLVED", outcome.report().evidence().get(0).callEdge().resolution());
    }

    @Test
    void resolvedEdgeDeclaredUnresolvedIsCorrectedWithWarning() {
        stubEvidenceContext(List.of(new CallEdgeLineView(12, "twice", "RESOLVED")));
        String raw = report("""
                [{"file":"src/A.java","startLine":10,"endLine":20,"note":"call",
                  "callEdge":{"callLine":12,"caller":"A.foo","callee":"twice","resolution":"UNRESOLVED"}}]
                """, "HIGH");
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(raw, 6L, 3L, 12, tracker);
        assertTrue(outcome.valid());
        ReportEvidenceItem item = outcome.report().evidence().get(0);
        assertEquals("RESOLVED", item.callEdge().resolution());
        assertFalse(item.unresolved());
        assertTrue(outcome.report().warnings().stream().anyMatch(w -> w.contains("纠正为 RESOLVED")));
    }

    @Test
    void declaredResolvedEdgeWithOtherUnresolvedEdgeInRangeIsFlagged() {
        stubEvidenceContext(List.of(new CallEdgeLineView(12, "twice", "RESOLVED"),
                new CallEdgeLineView(14, "helper", "UNRESOLVED")));
        String raw = report("""
                [{"file":"src/A.java","startLine":10,"endLine":20,"note":"call",
                  "callEdge":{"callLine":12,"caller":"A.foo","callee":"twice","resolution":"RESOLVED"}}]
                """, "HIGH");
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(raw, 6L, 3L, 12, tracker);
        assertTrue(outcome.valid());
        InvestigationReport report = outcome.report();
        ReportEvidenceItem item = report.evidence().get(0);
        assertTrue(item.unresolved());
        assertEquals(1, item.unresolvedCallEdges().size());
        assertEquals("helper", item.unresolvedCallEdges().get(0).calleeName());
        assertEquals(1, report.unresolvedEvidenceCount());
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("还存在未解析调用边")));
    }

    @Test
    void nonexistentCallEdgeIsRejected() {
        stubEvidenceContext(List.of(new CallEdgeLineView(12, "twice", "RESOLVED")));
        String raw = report("""
                [{"file":"src/A.java","startLine":10,"endLine":20,"note":"call",
                  "callEdge":{"callLine":13,"caller":"A.foo","callee":"twice","resolution":"RESOLVED"}}]
                """, "HIGH");
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(raw, 6L, 3L, 12, tracker);
        assertTrue(outcome.valid());
        assertEquals(0, outcome.report().evidenceSummary().valid());
        assertTrue(outcome.report().rejectedEvidence().get(0).reasons().get(0).contains("引用的调用边不存在"));
        assertEquals("LOW", outcome.report().confidence());
        assertTrue(outcome.report().confidenceAdjusted());
        assertEquals("LOW", outcome.report().rootCauseHypotheses().get(0).confidence());
    }

    @Test
    void emptyEvidenceForcesLowConfidence() {
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(report("[]", "HIGH"), 6L, 3L, 12, tracker);
        assertTrue(outcome.valid());
        InvestigationReport report = outcome.report();
        assertNotNull(report.evidenceSummary());
        assertEquals("LOW", report.confidence());
        assertTrue(report.confidenceAdjusted());
        assertEquals("LOW", report.rootCauseHypotheses().get(0).confidence());
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("置信度已降为 LOW")));
        assertNotNull(report.evidence());
        assertTrue(report.evidence().isEmpty());
    }

    @Test
    void evidenceOverLimitIsMovedToRejected() {
        stubReadableFile("src/A.java", 40L, 1, 2);
        stubReadableFile("src/B.java", 41L, 1, 2);
        when(callEdgeMapper.findByFileAndLineRange(anyLong(), anyLong(), anyInt(), anyInt())).thenReturn(List.of());
        String evidence = """
                [{"file":"src/A.java","startLine":1,"endLine":2,"note":"a"},
                 {"file":"src/B.java","startLine":1,"endLine":2,"note":"b"}]
                """;
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(report(evidence, "HIGH"), 6L, 3L, 1, tracker);
        assertTrue(outcome.valid());
        InvestigationReport report = outcome.report();
        assertEquals(2, report.evidenceSummary().submitted());
        assertEquals(1, report.evidenceSummary().valid());
        assertEquals(1, report.evidenceSummary().rejected());
        assertTrue(report.rejectedEvidence().get(0).reasons().get(0).contains("EVIDENCE_LIMIT_EXCEEDED"));
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("超过上限")));
    }

    @Test
    void structuralFailureReturnsNullReport() {
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate("", 6L, 3L, 12, tracker);
        assertFalse(outcome.valid());
        assertNull(outcome.report());
    }

    @Test
    void evidenceOutsideActuallyReadRangeIsRejectedAsNotRead() {
        when(indexedFileMapper.findByJobIdAndPath(3L, "src/A.java")).thenReturn(indexedFile(40L));
        when(sourceService.getSource(6L, "src/A.java", 10, 25)).thenReturn(
                new SourceView(6L, "sha", "src/A.java", "JAVA", 10, 25, 100,
                        List.of(new SourceLineView(10, "int x = 1;"))));
        tracker.record("src/A.java", 10, 20);

        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(
                report("[{\"file\":\"src/A.java\",\"startLine\":10,\"endLine\":25,\"note\":\"n\"}]", "HIGH"),
                6L, 3L, 12, tracker);

        assertTrue(outcome.valid());
        assertEquals(0, outcome.report().evidenceSummary().valid());
        assertEquals(1, outcome.report().evidenceSummary().rejected());
        assertTrue(outcome.report().rejectedEvidence().get(0).reasons().get(0).contains("未实际读取"));
        assertEquals("LOW", outcome.report().confidence());
        assertTrue(outcome.report().confidenceAdjusted());
    }

    @Test
    void evidenceNotReadFromAnyToolIsRejected() {
        stubReadableFile("src/A.java", 40L, 10, 20);
        tracker = new SourceReadTracker();

        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(
                report("[{\"file\":\"src/A.java\",\"startLine\":10,\"endLine\":20,\"note\":\"n\"}]", "HIGH"),
                6L, 3L, 12, tracker);

        assertTrue(outcome.valid());
        assertEquals(0, outcome.report().evidenceSummary().valid());
        assertTrue(outcome.report().rejectedEvidence().get(0).reasons().get(0).contains("未实际读取"));
        assertEquals("LOW", outcome.report().confidence());
    }

    @Test
    void evidenceCoveredByMultipleAdjacentReadsIsAccepted() {
        IndexedFile file = indexedFile(40L);
        file.setPath("src/A.java");
        when(indexedFileMapper.findByJobIdAndPath(3L, "src/A.java")).thenReturn(file);
        when(sourceService.getSource(6L, "src/A.java", 1, 30)).thenReturn(
                new SourceView(6L, "sha", "src/A.java", "JAVA", 1, 30, 100,
                        List.of(new SourceLineView(5, "if (status == 404) throw new BizException(NOT_FOUND);"))));
        tracker.record("src/A.java", 1, 20);
        tracker.record("src/A.java", 21, 30);

        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(
                report("[{\"file\":\"src/A.java\",\"startLine\":5,\"endLine\":30,\"note\":\"n\"}]", "HIGH"),
                6L, 3L, 12, tracker);

        assertTrue(outcome.valid());
        assertEquals(1, outcome.report().evidenceSummary().valid());
        assertEquals("HIGH", outcome.report().confidence());
    }

    @Test
    void commentOnlyEvidenceCapsConfidenceAtMedium() {
        IndexedFile file = indexedFile(42L);
        file.setPath("src/C.java");
        when(indexedFileMapper.findByJobIdAndPath(3L, "src/C.java")).thenReturn(file);
        List<SourceLineView> comments = List.of(
                new SourceLineView(27, "    /**"),
                new SourceLineView(28, "     * 数据来源：HTTP 调 auth-service"),
                new SourceLineView(29, "     */"),
                new SourceLineView(30, ""),
                new SourceLineView(31, "    // 注释说明"));
        when(sourceService.getSource(6L, "src/C.java", 27, 31)).thenReturn(
                new SourceView(6L, "sha", "src/C.java", "JAVA", 27, 31, 100, comments));
        tracker.record("src/C.java", 27, 31);

        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(
                report("[{\"file\":\"src/C.java\",\"startLine\":27,\"endLine\":31,\"note\":\"注释\"}]", "HIGH"),
                6L, 3L, 12, tracker);

        assertTrue(outcome.valid());
        InvestigationReport report = outcome.report();
        assertEquals(1, report.evidenceSummary().valid());
        assertEquals("MEDIUM", report.confidence());
        assertTrue(report.confidenceAdjusted());
        assertEquals("MEDIUM", report.rootCauseHypotheses().get(0).confidence());
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("注释或空行") && w.contains("MEDIUM")));
    }

    @Test
    void codeLineEvidenceKeepsHighConfidence() {
        IndexedFile file = indexedFile(42L);
        file.setPath("src/C.java");
        when(indexedFileMapper.findByJobIdAndPath(3L, "src/C.java")).thenReturn(file);
        List<SourceLineView> lines = List.of(
                new SourceLineView(109, "    private JsonNode get(String path) {"),
                new SourceLineView(110, "        if (status == 404) {"),
                new SourceLineView(111, "            throw new BizException(ErrorCode.NOT_FOUND, \"仓库不存在或不可访问\");"));
        when(sourceService.getSource(6L, "src/C.java", 109, 111)).thenReturn(
                new SourceView(6L, "sha", "src/C.java", "JAVA", 109, 111, 200, lines));
        tracker.record("src/C.java", 109, 111);

        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(
                report("[{\"file\":\"src/C.java\",\"startLine\":109,\"endLine\":111,\"note\":\"404 分支抛 NOT_FOUND\"}]", "HIGH"),
                6L, 3L, 12, tracker);

        assertTrue(outcome.valid());
        assertEquals("HIGH", outcome.report().confidence());
        assertFalse(outcome.report().confidenceAdjusted());
        assertTrue(outcome.report().warnings().isEmpty());
    }

    private void stubEvidenceContext(List<CallEdgeLineView> edges) {
        stubReadableFile("src/A.java", 40L, 10, 20);
        when(callEdgeMapper.findByFileAndLineRange(3L, 40L, 10, 20)).thenReturn(edges);
    }

    private void stubReadableFile(String path, Long fileId, int start, int end) {
        IndexedFile file = indexedFile(fileId);
        file.setPath(path);
        when(indexedFileMapper.findByJobIdAndPath(3L, path)).thenReturn(file);
        when(sourceService.getSource(6L, path, start, end)).thenReturn(
                new SourceView(6L, "sha", path, "JAVA", start, end, 100, List.of()));
        tracker.record(path, start, end);
    }

    private IndexedFile indexedFile(Long id) {
        IndexedFile file = new IndexedFile();
        file.setId(id);
        file.setIndexJobId(3L);
        file.setPath("src/A.java");
        file.setLanguage("JAVA");
        file.setParseStatus("PARSED");
        return file;
    }

    private static String report(String evidenceJson, String confidence) {
        return """
                {
                  "problemRestatement": "为什么 X 返回 Y",
                  "rootCauseHypotheses": [{"hypothesis": "根因 A", "confidence": "HIGH"}],
                  "evidence": %s,
                  "impactScope": "影响范围说明",
                  "fixSuggestions": ["修复方向"],
                  "confidence": "%s",
                  "uncertainties": ["不确定性"]
                }
                """.formatted(evidenceJson.trim(), confidence);
    }
}
