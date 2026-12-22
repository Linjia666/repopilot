package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class TextLinesTest {

    @Test
    void splitsLinesAndDropsOnlyTheFinalTrailingNewline() {
        assertEquals(List.of(), TextLines.lines(""));
        assertEquals(List.of("a", "b"), TextLines.lines("a\nb\n"));
        assertEquals(List.of("a", "b"), TextLines.lines("a\r\nb\r\n"));
        assertEquals(List.of("a", ""), TextLines.lines("a\n\n"));
        assertEquals(List.of(""), TextLines.lines("\n"));
        assertEquals(List.of("a", "b"), TextLines.lines("a\nb"));
        assertEquals(2, TextLines.lineCount("a\nb\n"));
    }

    @Test
    void decodesUtf8StrictlyAndStripsBom() throws Exception {
        assertEquals("abc", TextLines.decodeUtf8(new byte[]{'a', 'b', 'c'}));
        byte[] bom = "\uFEFFhello".getBytes(StandardCharsets.UTF_8);
        assertEquals("hello", TextLines.decodeUtf8(bom));
        assertThrows(CharacterCodingException.class, () -> TextLines.decodeUtf8(new byte[]{(byte) 0xC3, (byte) 0x28}));
    }

    @Test
    void detectsNulBytes() {
        assertFalse(TextLines.containsNul("normal text"));
        assertTrue(TextLines.containsNul("bin\0ary"));
    }

    @Test
    void detectsJavaFilesAndOtherLanguagesFromPathOnly() {
        assertTrue(Languages.isJava("src/main/java/com/acme/Foo.java"));
        assertFalse(Languages.isJava(".java/Foo.txt"));
        assertFalse(Languages.isJava("README.md"));
        assertEquals("JAVA", Languages.detect("Foo.JAVA"));
        assertEquals("YAML", Languages.detect("config/application.yml"));
        assertEquals("DOCKERFILE", Languages.detect("docker/Dockerfile"));
        assertEquals("OTHER", Languages.detect("LICENSE"));
    }
}
