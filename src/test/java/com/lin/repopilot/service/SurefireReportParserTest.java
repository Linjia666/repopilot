package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SurefireReportParserTest {

    @Test
    void parsesAllFourCaseStatusesWithDurationsAndFailureSummaries() {
        String xml = SurefireTestFixtures.suiteXml("com.mall.PayTest",
                "tests=\"4\" failures=\"1\" errors=\"1\" skipped=\"1\" time=\"0.05\"",
                SurefireTestFixtures.caseXml("okTest", "com.mall.PayTest", "0.01", "")
                        + SurefireTestFixtures.caseXml("failTest", "com.mall.PayTest", "0.015",
                        "<failure message=\"expected true but was false\" type=\"java.lang.AssertionError\">java.lang.AssertionError: stack line\n\tat A.java:1</failure>")
                        + SurefireTestFixtures.caseXml("errTest", "com.mall.PayTest", "0.02",
                        "<error message=\"NullPointerException\" type=\"java.lang.NullPointerException\">stack...</error>")
                        + SurefireTestFixtures.caseXml("skipTest", "com.mall.PayTest", "0.005",
                        "<skipped/>"));
        SurefireReportParser.ParseResult result = SurefireReportParser.parseFrame(
                SurefireTestFixtures.frameOfXml(xml));

        assertTrue(result.available());
        assertEquals(1, result.reportFileCount());
        assertEquals(4, result.cases().size());
        assertEquals("PASSED", result.cases().get(0).status());
        assertEquals(10L, result.cases().get(0).durationMs());
        assertEquals("FAILED", result.cases().get(1).status());
        assertEquals(15L, result.cases().get(1).durationMs());
        assertEquals("expected true but was false", result.cases().get(1).failureMessage());
        assertTrue(result.cases().get(1).failureDetail().contains("stack line"));
        assertEquals("ERROR", result.cases().get(2).status());
        assertEquals("SKIPPED", result.cases().get(3).status());
        assertNull(result.cases().get(3).failureMessage());
    }

    @Test
    void supportsTestsuitesWrapperAndClassnameFallback() {
        String xml = "<testsuites>"
                + SurefireTestFixtures.suiteXml("SuiteA", "tests=\"1\" failures=\"0\" errors=\"0\" skipped=\"0\"",
                "<testcase name=\"a\" time=\"0.1\"/>")
                + SurefireTestFixtures.suiteXml("SuiteB", "tests=\"1\" failures=\"0\" errors=\"0\" skipped=\"0\"",
                SurefireTestFixtures.caseXml("b", "", "bad-time", ""))
                + "</testsuites>";
        SurefireReportParser.ParseResult result = SurefireReportParser.parseFrame(
                SurefireTestFixtures.frameOfXml(xml));
        assertTrue(result.available());
        assertEquals(2, result.cases().size());
        assertEquals("SuiteA", result.cases().get(0).classname());
        assertEquals("SuiteB", result.cases().get(1).classname());
        assertNull(result.cases().get(1).durationMs());
    }

    @Test
    void rejectsDoctypeForXxeProtection() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE testsuite [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>"
                + "<testsuite name=\"x\" tests=\"1\" failures=\"0\" errors=\"0\" skipped=\"0\">"
                + "<testcase name=\"a\" classname=\"X\" time=\"0.1\">&xxe;</testcase></testsuite>";
        SurefireReportParser.ParseResult result = SurefireReportParser.parseFrame(
                SurefireTestFixtures.frameOfXml(xxe));
        assertFalse(result.available());
        assertEquals("PARSE_ERROR", result.reasonCode());
    }

    @Test
    void returnsParseErrorOnBrokenXmlOrNonSuiteRoot() {
        SurefireReportParser.ParseResult broken = SurefireReportParser.parseFrame(
                SurefireTestFixtures.frameOfXml("<testsuite><unclosed>"));
        assertFalse(broken.available());
        assertEquals("PARSE_ERROR", broken.reasonCode());

        SurefireReportParser.ParseResult wrongRoot = SurefireReportParser.parseFrame(
                SurefireTestFixtures.frameOfXml("<html><body>no tests</body></html>"));
        assertFalse(wrongRoot.available());
        assertEquals("PARSE_ERROR", wrongRoot.reasonCode());
    }

    @Test
    void returnsFrameInvalidWhenFrameCorruptedOrMissing() {
        SurefireReportParser.ParseResult bad = SurefireReportParser.parseFrame("\nM 1 3 0\nF 3 !!!!\nE\n");
        assertFalse(bad.available());
        assertEquals("FRAME_INVALID", bad.reasonCode());

        SurefireReportParser.ParseResult empty = SurefireReportParser.parseFrame("");
        assertFalse(empty.available());
        assertEquals("FRAME_INVALID", empty.reasonCode());
    }

    @Test
    void returnsTruncatedWhenOversizeFlagSet() {
        SurefireReportParser.ParseResult result = SurefireReportParser.parseFrame("\nM 0 0 1\nE\n");
        assertFalse(result.available());
        assertEquals("TRUNCATED", result.reasonCode());
    }

    @Test
    void returnsNoReportWhenZeroReportFiles() {
        SurefireReportParser.ParseResult result = SurefireReportParser.parseFrame("\nM 0 0 0\nE\n");
        assertFalse(result.available());
        assertEquals("NO_REPORT", result.reasonCode());
    }

    @Test
    void flagsAttributeMismatchAndAttributesReportFailure() {
        String xml = SurefireTestFixtures.suiteXml("S", "tests=\"1\" failures=\"1\" errors=\"0\" skipped=\"0\"",
                SurefireTestFixtures.caseXml("a", "S", "0.01", ""));
        SurefireReportParser.ParseResult result = SurefireReportParser.parseFrame(
                SurefireTestFixtures.frameOfXml(xml));
        assertTrue(result.available());
        assertTrue(result.attributesReportFailure());
        assertTrue(result.attributesMismatch());
        assertNotNull(result.parseNote());
        assertTrue(result.parseNote().contains("不一致"));
    }

    @Test
    void truncatesOverlongFailureMessageAndDetailAtParserLevel() {
        String huge = "x".repeat(15_000);
        String xml = SurefireTestFixtures.suiteXml("S", "tests=\"1\" failures=\"1\" errors=\"0\" skipped=\"0\"",
                SurefireTestFixtures.caseXml("a", "S", "0.01",
                        "<failure message=\"" + huge + "\">" + huge + "</failure>"));
        SurefireReportParser.ParseResult result = SurefireReportParser.parseFrame(
                SurefireTestFixtures.frameOfXml(xml));
        assertTrue(result.available());
        assertEquals(4_000, result.cases().get(0).failureMessage().length());
        assertEquals(12_000, result.cases().get(0).failureDetail().length());
    }

    @Test
    void fallsBackToFirstLineOrTypeWhenFailureMessageAttributeMissing() {
        String xml = SurefireTestFixtures.suiteXml("S", "tests=\"1\" failures=\"1\" errors=\"0\" skipped=\"0\"",
                SurefireTestFixtures.caseXml("a", "S", "0.01",
                        "<failure type=\"org.opentest4j.AssertionFailedError\">  first line detail  \n  second  </failure>"));
        SurefireReportParser.ParseResult result = SurefireReportParser.parseFrame(
                SurefireTestFixtures.frameOfXml(xml));
        assertTrue(result.available());
        assertEquals("first line detail", result.cases().get(0).failureMessage());
    }
}
