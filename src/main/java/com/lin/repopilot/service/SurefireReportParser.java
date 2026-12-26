package com.lin.repopilot.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Deterministic Surefire TEST-*.xml parser. No LLM is involved. External entities/DTDs are disabled
 * (XXE protection). Counts are computed from actual {@code <testcase>} elements; declared suite
 * attribute discrepancies are surfaced in {@code parseNote} and only make the verdict more conservative.
 */
public final class SurefireReportParser {

    public static final String PASSED = "PASSED";
    public static final String FAILED = "FAILED";
    public static final String ERROR = "ERROR";
    public static final String SKIPPED = "SKIPPED";

    private static final Pattern ANSI = Pattern.compile("\\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Pattern OSC = Pattern.compile("\\u001B\\][^\\u0007]*(?:\\u0007|\\u001B\\\\)");
    private static final int MAX_NAME_CHARS = 500;
    private static final int MAX_MESSAGE_RAW_CHARS = 4_000;
    private static final int MAX_DETAIL_RAW_CHARS = 12_000;

    private SurefireReportParser() {
    }

    public record ParsedCase(String suiteName, String classname, String testName, String status,
                             Long durationMs, String failureMessage, String failureDetail) {
    }

    public record ParseResult(boolean available, String reasonCode, String reason, String parseNote,
                              List<ParsedCase> cases, int reportFileCount,
                              boolean attributesReportFailure, boolean attributesMismatch) {
        static ParseResult unavailable(String code, String reason) {
            return new ParseResult(false, code, reason, null, List.of(), 0, false, false);
        }
    }

    public static ParseResult parseFrame(String frame) {
        SurefireFrameCodec.DecodedFrame decoded;
        try {
            decoded = SurefireFrameCodec.decode(frame);
        } catch (RuntimeException e) {
            return ParseResult.unavailable("FRAME_INVALID",
                    "Surefire 回传帧不完整或格式非法：" + e.getMessage());
        }
        if (decoded.oversize()) {
            return ParseResult.unavailable("TRUNCATED",
                    "Surefire 报告超出有界采集上限（文件数/单文件/总字节），未作为完整结果采信");
        }
        if (decoded.files().isEmpty()) {
            return ParseResult.unavailable("NO_REPORT", "容器内未发现 Surefire 报告文件（TEST-*.xml）");
        }

        List<ParsedCase> cases = new ArrayList<>();
        boolean attributesReportFailure = false;
        boolean attrsIncomplete = false;
        boolean attrMismatch = false;
        int suiteCount = 0;

        for (byte[] bytes : decoded.files()) {
            Document doc;
            try {
                doc = parseXml(bytes);
            } catch (Exception e) {
                return ParseResult.unavailable("PARSE_ERROR",
                        "Surefire XML 解析失败（已禁用外部实体）：" + e.getClass().getSimpleName());
            }
            List<Element> suites = collectSuites(doc.getDocumentElement());
            if (suites.isEmpty()) {
                return ParseResult.unavailable("PARSE_ERROR", "Surefire XML 中不含 <testsuite> 元素");
            }
            for (Element suite : suites) {
                suiteCount++;
                String suiteName = clean(suite.getAttribute("name"), MAX_NAME_CHARS);
                if (suiteName.isBlank()) {
                    suiteName = "(unnamed-suite)";
                }
                List<Element> suiteCases = directChildren(suite, "testcase");
                int suiteFailed = 0;
                int suiteError = 0;
                int suiteSkipped = 0;
                for (Element tc : suiteCases) {
                    ParsedCase pc = parseTestCase(suiteName, tc);
                    switch (pc.status()) {
                        case FAILED -> suiteFailed++;
                        case ERROR -> suiteError++;
                        case SKIPPED -> suiteSkipped++;
                        default -> {
                        }
                    }
                    cases.add(pc);
                }
                Integer testsAttr = intAttr(suite, "tests");
                Integer failAttr = intAttr(suite, "failures");
                Integer errAttr = intAttr(suite, "errors");
                Integer skipAttr = intAttr(suite, "skipped");
                if (testsAttr == null || failAttr == null || errAttr == null || skipAttr == null) {
                    attrsIncomplete = true;
                } else {
                    if (failAttr + errAttr > 0) {
                        attributesReportFailure = true;
                    }
                    if (failAttr != suiteFailed || errAttr != suiteError || skipAttr != suiteSkipped
                            || testsAttr != suiteCases.size()) {
                        attrMismatch = true;
                    }
                }
            }
        }

        if (suiteCount == 0) {
            return ParseResult.unavailable("NO_REPORT", "Surefire 报告中没有任何 testsuite");
        }
        String note = null;
        if (attrMismatch) {
            note = "部分 testsuite 计数属性与 testcase 明细不一致，结论已按保守规则处理";
        } else if (attrsIncomplete) {
            note = "部分 testsuite 缺少计数属性，计数按实际 testcase 明细统计";
        }
        return new ParseResult(true, null, null, note, List.copyOf(cases), decoded.files().size(),
                attributesReportFailure, attrMismatch);
    }

    private static ParsedCase parseTestCase(String suiteName, Element tc) {
        String classname = clean(tc.getAttribute("classname"), MAX_NAME_CHARS);
        if (classname.isBlank()) {
            classname = suiteName;
        }
        String testName = clean(tc.getAttribute("name"), MAX_NAME_CHARS);
        if (testName.isBlank()) {
            testName = "(unnamed-test)";
        }
        Long durationMs = parseDurationMs(tc.getAttribute("time"));

        String status = PASSED;
        Element failureEl = null;
        Element errorEl = null;
        boolean skipped = false;
        for (Element child : directChildren(tc, null)) {
            String tag = child.getTagName();
            if ("error".equals(tag)) {
                errorEl = child;
            } else if ("failure".equals(tag)) {
                failureEl = child;
            } else if ("skipped".equals(tag)) {
                skipped = true;
            }
        }
        String failureMessage = null;
        String failureDetail = null;
        if (errorEl != null) {
            status = ERROR;
            failureMessage = failureMessageOf(errorEl);
            failureDetail = clean(errorEl.getTextContent(), MAX_DETAIL_RAW_CHARS);
        } else if (failureEl != null) {
            status = FAILED;
            failureMessage = failureMessageOf(failureEl);
            failureDetail = clean(failureEl.getTextContent(), MAX_DETAIL_RAW_CHARS);
        } else if (skipped) {
            status = SKIPPED;
        }
        return new ParsedCase(suiteName, classname, testName, status, durationMs,
                failureMessage, failureDetail == null || failureDetail.isBlank() ? null : failureDetail);
    }

    private static String failureMessageOf(Element el) {
        String msg = clean(el.getAttribute("message"), MAX_MESSAGE_RAW_CHARS);
        if (msg == null || msg.isBlank()) {
            String text = clean(el.getTextContent(), MAX_MESSAGE_RAW_CHARS);
            if (text != null && !text.isBlank()) {
                int nl = text.indexOf('\n');
                msg = (nl >= 0 ? text.substring(0, nl) : text).strip();
            }
        }
        if (msg == null || msg.isBlank()) {
            String type = clean(el.getAttribute("type"), 200);
            return type == null || type.isBlank() ? "(无失败摘要)" : type;
        }
        return msg;
    }

    private static Long parseDurationMs(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            double sec = Double.parseDouble(raw.trim());
            if (!Double.isFinite(sec) || sec < 0) {
                return null;
            }
            return Math.round(sec * 1000.0);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer intAttr(Element el, String name) {
        String raw = el.getAttribute(name);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            int v = Integer.parseInt(raw.trim());
            return v >= 0 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static List<Element> collectSuites(Element root) {
        List<Element> out = new ArrayList<>();
        if (root == null) {
            return out;
        }
        if ("testsuite".equals(root.getTagName())) {
            out.add(root);
        }
        NodeList all = root.getElementsByTagName("testsuite");
        for (int i = 0; i < all.getLength(); i++) {
            out.add((Element) all.item(i));
        }
        return out;
    }

    private static List<Element> directChildren(Element parent, String tagFilter) {
        List<Element> out = new ArrayList<>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node n = nodes.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE) {
                Element e = (Element) n;
                if (tagFilter == null || tagFilter.equals(e.getTagName())) {
                    out.add(e);
                }
            }
        }
        return out;
    }

    private static Document parseXml(byte[] bytes)
            throws ParserConfigurationException, SAXException, IOException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new ByteArrayInputStream(bytes));
    }

    private static String clean(String raw, int maxChars) {
        if (raw == null) {
            return null;
        }
        String s = raw.replace("\u0000", "");
        s = OSC.matcher(s).replaceAll("");
        s = ANSI.matcher(s).replaceAll("");
        s = s.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (s.isEmpty()) {
            return "";
        }
        return s.length() > maxChars ? s.substring(0, maxChars) : s;
    }
}
