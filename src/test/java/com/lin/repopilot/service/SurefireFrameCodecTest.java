package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class SurefireFrameCodecTest {

    @Test
    void extractWithoutFrameReturnsOriginalLog() {
        SurefireFrameCodec.FrameParts parts = SurefireFrameCodec.extract("[INFO] BUILD SUCCESS\n");
        assertNull(parts.frame());
        assertEquals("[INFO] BUILD SUCCESS\n", parts.logOutput());
    }

    @Test
    void extractRemovesCompleteFrameAndKeepsSurroundingLogs() {
        String inner = SurefireTestFixtures.frameOfXml(SurefireTestFixtures.passingSuiteXml());
        String combined = "[INFO] mvn start\n" + SurefireFrameCodec.BEGIN_MARKER + inner
                + SurefireFrameCodec.END_MARKER + "\n[INFO] done\n";
        SurefireFrameCodec.FrameParts parts = SurefireFrameCodec.extract(combined);
        assertNotNull(parts.frame());
        assertFalse(parts.logOutput().contains("__RP_SUREFIRE"));
        assertFalse(parts.logOutput().contains("F "));
        assertTrue(parts.logOutput().contains("[INFO] mvn start"));
        assertTrue(parts.logOutput().contains("[INFO] done"));
        assertEquals(1, SurefireFrameCodec.decode(parts.frame()).files().size());
    }

    @Test
    void extractReturnsPartialFrameWhenEndMarkerMissing() {
        String combined = "log\n" + SurefireFrameCodec.BEGIN_MARKER + "\nM 1 10 0\nF 10 abc";
        SurefireFrameCodec.FrameParts parts = SurefireFrameCodec.extract(combined);
        assertEquals("log\n", parts.logOutput());
        assertNotNull(parts.frame());
        assertThrows(IllegalArgumentException.class, () -> SurefireFrameCodec.decode(parts.frame()));
    }

    @Test
    void decodeRoundTripsXmlBytesAndFlagsOversize() throws Exception {
        String xml = SurefireTestFixtures.passingSuiteXml();
        SurefireFrameCodec.DecodedFrame decoded = SurefireFrameCodec.decode(
                SurefireTestFixtures.frameOfXml(xml));
        assertFalse(decoded.oversize());
        assertEquals(xml, new String(decoded.files().get(0), StandardCharsets.UTF_8));

        SurefireFrameCodec.DecodedFrame over = SurefireFrameCodec.decode("\nM 0 0 1\nE\n");
        assertTrue(over.oversize());
        assertTrue(over.files().isEmpty());
    }

    @Test
    void decodeRejectsMalformedHeaderAndTruncation() {
        assertThrows(IllegalArgumentException.class, () -> SurefireFrameCodec.decode(""));
        assertThrows(IllegalArgumentException.class, () -> SurefireFrameCodec.decode("X 0 0 0\nE"));
        assertThrows(IllegalArgumentException.class, () -> SurefireFrameCodec.decode("M 999 0 0\nE"));
        assertThrows(IllegalArgumentException.class, () -> SurefireFrameCodec.decode("M 1 3 0\nF 3 aaa"));
        assertThrows(IllegalArgumentException.class, () -> SurefireFrameCodec.decode("M 1 3 0\nF 4 \"a\"\nE"));
    }

    @Test
    void decodeRejectsInvalidBase64AndByteMismatch() {
        assertThrows(IllegalArgumentException.class,
                () -> SurefireFrameCodec.decode("M 1 3 0\nF 3 !!!!\nE"));
        assertThrows(IllegalArgumentException.class,
                () -> SurefireFrameCodec.decode("M 1 5 0\nF 3 YWJj\nE"));
    }

    @Test
    void collectorKeepsHeadAndOverflowTailWithoutDuplication() throws Exception {
        DockerSandboxRunner.BoundedOutputCollector collector =
                new DockerSandboxRunner.BoundedOutputCollector(16, 32);
        String input = "0123456789abcdefghijABCDEFGHIJ"; // 30 chars: head 16 + overflow 14 (no middle dropped)
        collector.consume(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
        String text = collector.text();
        assertEquals("0123456789abcdef\n" + input.substring(16), text);
        assertFalse(text.contains("中间输出已省略"));
    }

    @Test
    void collectorMarksDroppedMiddleAndPreservesTailFrame() throws Exception {
        DockerSandboxRunner.BoundedOutputCollector collector =
                new DockerSandboxRunner.BoundedOutputCollector(1024, SurefireFrameCodec.TAIL_COLLECT_BYTES);
        StringBuilder big = new StringBuilder("[ERROR] Could not resolve dependencies for project x\n");
        while (big.length() < 215_000) {
            big.append("[INFO] downloading-ish progress line to fill middle buffer capacity 0123456789\n");
        }
        String xml = SurefireTestFixtures.passingSuiteXml();
        String inner = SurefireTestFixtures.frameOfXml(xml);
        big.append(SurefireFrameCodec.BEGIN_MARKER).append(inner).append(SurefireFrameCodec.END_MARKER).append('\n');
        collector.consume(new ByteArrayInputStream(big.toString().getBytes(StandardCharsets.UTF_8)));

        String text = collector.text();
        assertTrue(text.contains("中间输出已省略"));
        assertTrue(text.contains("Could not resolve dependencies"));
        SurefireFrameCodec.FrameParts parts = SurefireFrameCodec.extract(text);
        assertNotNull(parts.frame());
        assertEquals(xml, new String(SurefireFrameCodec.decode(parts.frame()).files().get(0), StandardCharsets.UTF_8));
        assertFalse(parts.logOutput().contains("__RP_SUREFIRE"));
    }

    @Test
    void singleArgCollectorKeepsOriginalHeadOnlyBehavior() throws Exception {
        DockerSandboxRunner.BoundedOutputCollector collector =
                new DockerSandboxRunner.BoundedOutputCollector(10);
        collector.consume(new ByteArrayInputStream("abcdefghijklmnop".getBytes(StandardCharsets.UTF_8)));
        assertEquals("abcdefghij", collector.text());
    }
}
