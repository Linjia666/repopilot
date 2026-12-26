package com.lin.repopilot.service;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

final class SurefireTestFixtures {

    private SurefireTestFixtures() {
    }

    static String frameOfXml(String... xmls) {
        StringBuilder body = new StringBuilder();
        long total = 0;
        for (String xml : xmls) {
            byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
            body.append("F ").append(bytes.length).append(' ')
                    .append(Base64.getEncoder().encodeToString(bytes)).append('\n');
            total += bytes.length;
        }
        return "\nM " + xmls.length + " " + total + " 0\n" + body + "E\n";
    }

    static String caseXml(String name, String cls, String time, String child) {
        return "<testcase name=\"" + name + "\" classname=\"" + cls + "\" time=\"" + time + "\">"
                + (child == null ? "" : child) + "</testcase>";
    }

    static String suiteXml(String name, String attrs, String cases) {
        return "<testsuite name=\"" + name + "\" " + attrs + ">" + cases + "</testsuite>";
    }

    static String passingSuiteXml() {
        return suiteXml("com.mall.PayCallbackServiceTest",
                "tests=\"2\" failures=\"0\" errors=\"0\" skipped=\"0\" time=\"0.012\"",
                caseXml("normalNotifyCreditsOnce", "com.mall.PayCallbackServiceTest", "0.008", "")
                        + caseXml("rejectsNonPositiveAmount", "com.mall.PayCallbackServiceTest", "0.004", ""));
    }
}
