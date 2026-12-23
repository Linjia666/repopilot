package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.service.UnifiedDiffGenerator.FileChange;
import java.util.List;
import org.junit.jupiter.api.Test;

class UnifiedDiffGeneratorTest {

    private final UnifiedDiffGenerator generator = new UnifiedDiffGenerator();

    @Test
    void replacesOneLineWithThreeContextLines() {
        String original = lines(10);
        String modified = original.replace("line5", "line5-fixed");
        String diff = generator.generate(List.of(new FileChange("src/A.java", original, modified)), 3);
        String expected = "--- a/src/A.java\n"
                + "+++ b/src/A.java\n"
                + "@@ -2,7 +2,7 @@\n"
                + " line2\n"
                + " line3\n"
                + " line4\n"
                + "-line5\n"
                + "+line5-fixed\n"
                + " line6\n"
                + " line7\n"
                + " line8\n";
        assertEquals(expected, diff);
    }

    @Test
    void insertsAtStartAndDeletesLineWithZeroContext() {
        String original = "a\nb\nc\n";
        String inserted = "x\n" + original;
        assertEquals("--- a/f\n+++ b/f\n@@ -1,3 +1,4 @@\n+x\n a\n b\n c\n",
                generator.generate(List.of(new FileChange("f", original, inserted)), 3));
        String deleted = "a\nc\n";
        assertEquals("--- a/f\n+++ b/f\n@@ -2 +1,0 @@\n-b\n",
                generator.generate(List.of(new FileChange("f", original, deleted)), 0));
        assertEquals("--- a/f\n+++ b/f\n@@ -1,0 +2 @@\n+x\n",
                generator.generate(List.of(new FileChange("f", "a\n", "a\nx\n")), 0));
    }

    @Test
    void splitsHunksWhenChangesAreFarApartAndMergesWhenContextOverlaps() {
        String original = lines(30);
        String modified = original.replace("line1\n", "line1-fixed\n").replace("line30\n", "line30-fixed\n");
        String diff = generator.generate(List.of(new FileChange("f", original, modified)), 3);
        assertTrue(diff.contains("@@ -1,4 +1,4 @@"), diff);
        assertTrue(diff.contains("@@ -27,4 +27,4 @@"), diff);
        assertFalse(diff.contains("line15"), diff);

        String near = lines(20);
        String nearModified = near.replace("line5\n", "line5-fixed\n").replace("line10\n", "line10-fixed\n");
        String nearDiff = generator.generate(List.of(new FileChange("f", near, nearModified)), 3);
        assertEquals(1, nearDiff.split("@@ -", -1).length - 1, nearDiff);
    }

    @Test
    void marksMissingTrailingNewline() {
        String diff = generator.generate(List.of(new FileChange("f", "a\nb", "a\nc")), 1);
        assertTrue(diff.contains("-b\n\\ No newline at end of file\n"), diff);
        assertTrue(diff.contains("+c\n\\ No newline at end of file\n"), diff);
        String withNewline = generator.generate(List.of(new FileChange("f", "a\nb\n", "a\nc\n")), 1);
        assertFalse(withNewline.contains("No newline"), withNewline);
    }

    @Test
    void skipsUnchangedFilesAndPreservesOrderAcrossFiles() {
        String diff = generator.generate(List.of(
                new FileChange("unchanged", "a\n", "a\n"),
                new FileChange("second", "a\nb\n", "a\nc\n"),
                new FileChange("first", "x\ny\n", "x\nz\n")), 1);
        assertFalse(diff.contains("unchanged"), diff);
        assertTrue(diff.indexOf("--- a/second") < diff.indexOf("--- a/first"), diff);
    }

    @Test
    void handlesLargeInputWithLinearFallback() {
        StringBuilder original = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            original.append("line-").append(i).append('\n');
        }
        String modified = original.toString().replace("line-2500\n", "line-2500-fixed\n");
        String diff = generator.generate(List.of(new FileChange("big.java", original.toString(), modified)), 1);
        assertTrue(diff.contains("-line-2500\n+line-2500-fixed\n"), diff.substring(0, Math.min(500, diff.length())));
        assertTrue(diff.contains("--- a/big.java"));
    }

    @Test
    void returnsEmptyStringForNoChanges() {
        assertEquals("", generator.generate(List.of(), 3));
        assertEquals("", generator.generate(List.of(new FileChange("f", "a\n", "a\n")), 3));
    }

    private static String lines(int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            sb.append("line").append(i).append('\n');
        }
        return sb.toString();
    }
}
