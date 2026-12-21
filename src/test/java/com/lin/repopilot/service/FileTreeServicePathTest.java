package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import org.junit.jupiter.api.Test;

class FileTreeServicePathTest {

    @Test
    void normalizesValidPaths() {
        assertEquals("", FileTreeService.normalizePath(null));
        assertEquals("", FileTreeService.normalizePath(""));
        assertEquals("src/main", FileTreeService.normalizePath("src/main"));
        assertEquals("src/main", FileTreeService.normalizePath("src/main/"));
        assertEquals(".github/workflows", FileTreeService.normalizePath(".github/workflows"));
    }

    @Test
    void rejectsTraversalAttempts() {
        String[] bad = {
                "../etc/passwd", "..", ".", "src/../../etc", "/etc/passwd", "\\windows\\system32",
                "src\\main", "src//main", "C:/Windows", "src/./main", "src/main/..", "\u0000abc"
        };
        for (String path : bad) {
            BizException ex = assertThrows(BizException.class, () -> FileTreeService.normalizePath(path), "path=" + path);
            assertEquals(ErrorCode.PATH_FORBIDDEN, ex.errorCode(), "path=" + path);
        }
    }
}
