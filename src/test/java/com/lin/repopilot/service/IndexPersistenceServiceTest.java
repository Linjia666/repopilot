package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.SecretFindingMapper;
import com.lin.repopilot.mapper.SecretScanMapper;
import com.lin.repopilot.model.entity.CallEdge;
import com.lin.repopilot.model.entity.CodeSymbol;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.SecretFinding;
import com.lin.repopilot.model.entity.SecretScan;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class IndexPersistenceServiceTest {

    private IndexJobMapper indexJobMapper;
    private IndexedFileMapper indexedFileMapper;
    private CodeSymbolMapper codeSymbolMapper;
    private CallEdgeMapper callEdgeMapper;
    private SecretScanMapper secretScanMapper;
    private SecretFindingMapper secretFindingMapper;
    private IndexPersistenceService service;

    @BeforeEach
    void setUp() {
        indexJobMapper = mock(IndexJobMapper.class);
        indexedFileMapper = mock(IndexedFileMapper.class);
        codeSymbolMapper = mock(CodeSymbolMapper.class);
        callEdgeMapper = mock(CallEdgeMapper.class);
        secretScanMapper = mock(SecretScanMapper.class);
        secretFindingMapper = mock(SecretFindingMapper.class);
        service = new IndexPersistenceService(indexJobMapper, indexedFileMapper, codeSymbolMapper, callEdgeMapper,
                secretScanMapper, secretFindingMapper);
    }

    @Test
    void persistsFilesSymbolsParentLinksAndEdgesThenSwitchesVersion() {
        List<IndexedFile> files = List.of(indexedFile("src/A.java", 10L), indexedFile("src/B.java", 20L));
        when(indexedFileMapper.findByIndexJobId(7L)).thenReturn(files);

        AtomicLong symbolIds = new AtomicLong(100);
        List<CodeSymbol> insertedSymbols = new ArrayList<>();
        when(codeSymbolMapper.insert(any(CodeSymbol.class))).thenAnswer(invocation -> {
            CodeSymbol symbol = invocation.getArgument(0);
            symbol.setId(symbolIds.getAndIncrement());
            insertedSymbols.add(symbol);
            return 1;
        });
        List<CallEdge> insertedEdges = new ArrayList<>();
        when(callEdgeMapper.batchInsert(anyList())).thenAnswer(invocation -> {
            insertedEdges.addAll(invocation.getArgument(0));
            return insertedEdges.size();
        });
        when(indexJobMapper.markSuccess(anyLong(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(),
                anyInt(), anyInt(), anyLong(), any(LocalDateTime.class))).thenReturn(1);

        List<JavaCodeAnalyzer.SymbolDraft> symbols = List.of(
                symbol(-1, "src/A.java", "CLASS", "A", "com.demo.A", "class A", null),
                symbol(0, "src/A.java", "METHOD", "run", "com.demo.A.run", "run()", "com.demo.A.run()"),
                symbol(0, "src/A.java", "FIELD", "name", "com.demo.A.name", "String name", null));
        List<JavaCodeAnalyzer.CallDraft> calls = List.of(
                new JavaCodeAnalyzer.CallDraft("src/A.java", 1, "run", 5, 1),
                new JavaCodeAnalyzer.CallDraft("src/A.java", 1, "println", 6, null));
        LocalDateTime finishedAt = LocalDateTime.of(2026, 1, 2, 3, 4, 5);

        service.switchIndex(7L, 3L, files, symbols, calls, 1, 0, 1, 0, 1, 1, 987L, finishedAt,
                SecretScanner.ScanResult.empty(0));

        verify(indexedFileMapper).batchInsert(files);
        assertEquals(3, insertedSymbols.size());
        assertEquals(List.of(100L, 101L, 102L), insertedSymbols.stream().map(CodeSymbol::getId).toList());
        assertNull(insertedSymbols.get(0).getParentSymbolId());
        assertEquals(100L, insertedSymbols.get(1).getParentSymbolId());
        assertEquals(100L, insertedSymbols.get(2).getParentSymbolId());
        assertEquals(10L, insertedSymbols.get(0).getFileId());
        assertEquals(7L, insertedSymbols.get(0).getIndexJobId());
        assertEquals("com.demo.A.run()", insertedSymbols.get(1).getQualifiedSignature());

        assertEquals(2, insertedEdges.size());
        CallEdge resolved = insertedEdges.get(0);
        assertEquals(7L, resolved.getIndexJobId());
        assertEquals(101L, resolved.getCallerSymbolId());
        assertEquals(101L, resolved.getCalleeSymbolId());
        assertEquals("run", resolved.getCalleeName());
        assertEquals("run()", resolved.getCalleeSignature());
        assertEquals("com.demo.A.run", resolved.getCalleeQualifiedName());
        assertEquals(10L, resolved.getCallFileId());
        assertEquals(5, resolved.getCallLine());
        assertEquals("RESOLVED", resolved.getResolutionStatus());

        CallEdge unresolved = insertedEdges.get(1);
        assertEquals(101L, unresolved.getCallerSymbolId());
        assertNull(unresolved.getCalleeSymbolId());
        assertEquals("println", unresolved.getCalleeName());
        assertNull(unresolved.getCalleeSignature());
        assertNull(unresolved.getCalleeQualifiedName());
        assertEquals("UNRESOLVED", unresolved.getResolutionStatus());

        verify(indexJobMapper).markSuccess(7L, 1, 0, 1, 0, 3, 2, 1, 1, 987L, finishedAt);
        verify(indexJobMapper).deleteOtherSuccess(3L, 7L);
    }

    @Test
    void throwsWithoutDeletingOldVersionWhenJobIsNoLongerIndexing() {
        List<IndexedFile> files = List.of(indexedFile("src/A.java", 10L));
        when(indexedFileMapper.findByIndexJobId(7L)).thenReturn(files);
        when(indexJobMapper.markSuccess(anyLong(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(),
                anyInt(), anyInt(), anyLong(), any(LocalDateTime.class))).thenReturn(0);

        assertThrows(IllegalStateException.class, () -> service.switchIndex(
                7L, 3L, files, List.of(), List.of(), 1, 0, 0, 0, 0, 0, 10L, LocalDateTime.now(),
                SecretScanner.ScanResult.empty(0)));

        verify(indexJobMapper, never()).deleteOtherSuccess(anyLong(), anyLong());
    }

    @Test
    void throwsWhenSymbolReferencesUnknownFile() {
        when(indexedFileMapper.findByIndexJobId(7L)).thenReturn(List.of(indexedFile("src/A.java", 10L)));
        when(indexJobMapper.markSuccess(anyLong(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(),
                anyInt(), anyInt(), anyLong(), any(LocalDateTime.class))).thenReturn(1);
        List<JavaCodeAnalyzer.SymbolDraft> symbols = List.of(
                symbol(-1, "src/Missing.java", "CLASS", "Missing", "com.demo.Missing", "class Missing", null));

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> service.switchIndex(
                7L, 3L, List.of(indexedFile("src/A.java", 10L)), symbols, List.of(),
                1, 0, 0, 0, 0, 0, 10L, LocalDateTime.now(), SecretScanner.ScanResult.empty(0)));
        assertEquals("索引文件记录缺失：src/Missing.java", error.getMessage());
        verify(indexJobMapper, never()).deleteOtherSuccess(anyLong(), anyLong());
    }

    @Test
    void persistsSecretScanSummaryAndMaskedFindings() {
        List<IndexedFile> files = List.of(indexedFile("src/A.java", 10L));
        when(indexedFileMapper.findByIndexJobId(7L)).thenReturn(files);
        when(indexJobMapper.markSuccess(anyLong(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(),
                anyInt(), anyInt(), anyLong(), any(LocalDateTime.class))).thenReturn(1);
        List<SecretFinding> inserted = new ArrayList<>();
        when(secretFindingMapper.batchInsert(anyList())).thenAnswer(invocation -> {
            inserted.addAll(invocation.getArgument(0));
            return inserted.size();
        });
        SecretScanner.ScanResult scan = new SecretScanner.ScanResult(List.of(
                new SecretScanner.Finding("src/A.java", 3, "PASSWORD", "Fa***23"),
                new SecretScanner.Finding("application.properties", 1, "API_KEY", "sk***34")),
                5, 2, true);

        service.switchIndex(7L, 3L, files, List.of(), List.of(),
                1, 0, 0, 0, 0, 0, 10L, LocalDateTime.of(2026, 1, 2, 3, 4), scan);

        ArgumentCaptor<SecretScan> scanCaptor = ArgumentCaptor.forClass(SecretScan.class);
        verify(secretScanMapper).insert(scanCaptor.capture());
        SecretScan saved = scanCaptor.getValue();
        assertEquals(7L, saved.getIndexJobId());
        assertEquals(5, saved.getFilesScanned());
        assertEquals(2, saved.getFilesSkippedSensitive());
        assertEquals(2, saved.getFindingCount());
        assertTrue(saved.getTruncated());
        assertEquals(2, inserted.size());
        assertEquals(7L, inserted.get(0).getIndexJobId());
        assertEquals("src/A.java", inserted.get(0).getPath());
        assertEquals(3, inserted.get(0).getLineNo());
        assertEquals("PASSWORD", inserted.get(0).getFindingType());
        assertEquals("Fa***23", inserted.get(0).getMaskedSnippet());
        verify(indexJobMapper).deleteOtherSuccess(3L, 7L);
    }

    private static IndexedFile indexedFile(String path, long id) {
        IndexedFile file = new IndexedFile();
        file.setId(id);
        file.setIndexJobId(7L);
        file.setPath(path);
        file.setParseStatus("PARSED");
        return file;
    }

    private static JavaCodeAnalyzer.SymbolDraft symbol(int parentIndex, String filePath, String kind, String name,
                                                       String qualifiedName, String signature,
                                                       String qualifiedSignature) {
        return new JavaCodeAnalyzer.SymbolDraft(parentIndex, filePath, kind, name, qualifiedName, signature,
                qualifiedSignature, "public", 1, 2);
    }
}
