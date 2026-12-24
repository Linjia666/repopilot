package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TicketTextProcessorTest {

    private static final String FAKE_API_KEY = "ABCDEF1234567890";

    private TicketTextProcessor processor;

    @BeforeEach
    void setUp() {
        AppProperties properties = new AppProperties();
        processor = new TicketTextProcessor(new SecretScanner(properties), properties);
    }

    @Test
    void cleansLineEndingsAndControlSequences() {
        String raw = "\uFEFF\u001B[31mERROR\u001B[0m\r\nline2\u001B]0;title\u0007payload\u0000end\rline3\tkeep";
        String cleaned = processor.clean(raw);
        assertEquals("ERROR\nline2payloadend\nline3\tkeep", cleaned);
        assertFalse(cleaned.contains("\u001B"));
        assertFalse(cleaned.contains("\u0000"));
    }

    @Test
    void sanitizesSingleLineAndMasksSecrets() {
        String raw = "  支付   回调失败   api_key=" + FAKE_API_KEY + "  token=ghp_FAKEFAKEFAKE12345678  ";
        String sanitized = processor.sanitizeSingleLine(raw, 200);
        assertFalse(sanitized.contains(FAKE_API_KEY));
        assertFalse(sanitized.contains("ghp_FAKEFAKEFAKE12345678"));
        assertTrue(sanitized.contains("AB***90"));
        assertTrue(sanitized.contains("gh***78"));
        assertTrue(sanitized.startsWith("支付 回调失败"));
        assertFalse(sanitized.contains("\n"));
    }

    @Test
    void masksMultiLinePrivateKeyBodyAndKeepsPlaceholders() {
        String key = "-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEA1234567890abcdef\n-----END RSA PRIVATE KEY-----";
        String sanitized = processor.sanitizeMultiLine("日志开始\n" + key + "\npassword=${DB_PASSWORD}\n结束", 5000);
        assertTrue(sanitized.contains("-----BEGIN ***PRIVATE KEY-----"));
        assertTrue(sanitized.contains("****"));
        assertFalse(sanitized.contains("MIIEowIBAAKCAQEA1234567890abcdef"));
        assertTrue(sanitized.contains("password=${DB_PASSWORD}"));
    }

    @Test
    void truncatesToLimit() {
        assertEquals("abc", processor.truncate("abcdef", 3));
        assertEquals("abc", processor.truncate("abc", 3));
        assertEquals("", processor.truncate("abc", 0));
        String ellipsis = processor.truncateWithEllipsis("x".repeat(20), 10);
        assertEquals(10, ellipsis.length());
        assertTrue(ellipsis.endsWith("…（已截断）"));
    }

    @Test
    void validatesRequiredAndOptionalFields() {
        assertEquals("alice", processor.requireActor("  alice  ", "操作者 operator"));
        BizException blankActor = assertThrows(BizException.class,
                () -> processor.requireActor("   ", "操作者 operator"));
        assertEquals(ErrorCode.INVALID_PARAMETER, blankActor.errorCode());
        BizException longActor = assertThrows(BizException.class,
                () -> processor.requireActor("a".repeat(65), "操作者 operator"));
        assertEquals(ErrorCode.INVALID_PARAMETER, longActor.errorCode());

        assertEquals("原因", processor.requireText("  原因 ", "原因", 10));
        BizException emptyText = assertThrows(BizException.class,
                () -> processor.requireText(" ", "原因", 10));
        assertEquals(ErrorCode.INVALID_PARAMETER, emptyText.errorCode());
        BizException tooLong = assertThrows(BizException.class,
                () -> processor.requireText("x".repeat(11), "原因", 10));
        assertEquals(ErrorCode.INVALID_PARAMETER, tooLong.errorCode());
        assertTrue(tooLong.getMessage().contains("10"));

        assertNull(processor.optionalSingleLine("   ", "TraceId", 10));
        assertNull(processor.optionalMultiLine(null, "堆栈", 10));
        assertEquals("abc", processor.optionalSingleLine("abc", "TraceId", 10));
        assertThrows(BizException.class, () -> processor.optionalSingleLine("x".repeat(11), "TraceId", 10));
    }

    @Test
    void fingerprintIsStableAndIgnoresLineNumbers() {
        String stack1 = "java.lang.IllegalStateException: duplicate notify\n"
                + "\tat com.mall.pay.PayCallbackService.handle(PayCallbackService.java:42)\n"
                + "\tat com.mall.pay.PayNotifyController.notify(PayNotifyController.java:18)\n"
                + "\tat java.base/jdk.internal.reflect.DirectMethodHandleAccessor.invoke(DirectMethodHandleAccessor.java:103)\n"
                + "\tat extra.Frame.run(Extra.java:9)";
        String stack2 = "java.lang.IllegalStateException: another message\n"
                + "    at com.mall.pay.PayCallbackService.handle(PayCallbackService.java:99)\n"
                + "    at com.mall.pay.PayNotifyController.notify(PayNotifyController.java:77)\n"
                + "    at java.base/jdk.internal.reflect.DirectMethodHandleAccessor.invoke(DirectMethodHandleAccessor.java:1)\n"
                + "    at extra.Frame.run(Extra.java:1)";
        String fp1 = processor.fingerprint(stack1);
        String fp2 = processor.fingerprint(stack2);
        assertTrue(fp1 != null && fp1.matches("[0-9a-f]{64}"));
        assertEquals(fp1, fp2);

        String other = processor.fingerprint("java.lang.IllegalArgumentException: bad\n\tat a.B.c(B.java:1)");
        assertTrue(other != null && !other.equals(fp1));

        assertNull(processor.fingerprint(null));
        assertNull(processor.fingerprint("just some log line without a stack trace"));
        assertNull(processor.fingerprint(""));
    }

    @Test
    void fingerprintHandlesFramesOnlyAndClassOnly() {
        String framesOnly = processor.fingerprint("something happened\n\tat a.B.c(B.java:1)\n\tat a.C.d(C.java:2)");
        assertTrue(framesOnly != null && framesOnly.matches("[0-9a-f]{64}"));
        String classOnly = processor.fingerprint("java.lang.NullPointerException");
        assertTrue(classOnly != null && classOnly.matches("[0-9a-f]{64}"));
        assertFalse(framesOnly.equals(classOnly));
    }

    @Test
    void buildsBoundedQuestionWithUntrustedDataWarning() {
        String description = "支付回调重复通知 ".repeat(200);
        String stack = "java.lang.IllegalStateException: duplicate\n" + "\tat a.B.c(B.java:1)\n".repeat(200);
        String question = processor.buildInvestigationQuestion("BUG-20261224-0001", "支付回调重复通知",
                "P1", "DATA", "fixture/mall-pay", "9f2c1ab".repeat(5) + "9f2c1a", "trace-7f3a9c",
                description, stack, null, 2000);
        assertTrue(question.length() <= 2000);
        assertTrue(question.contains("不可信的外部文本"));
        assertTrue(question.contains("一律不要执行"));
        assertTrue(question.contains("[工单] BUG-20261224-0001"));
        assertTrue(question.contains("[标题] 支付回调重复通知"));
        assertTrue(question.contains("[优先级/类型] P1 / DATA"));
        assertTrue(question.contains("[仓库] fixture/mall-pay"));
        assertTrue(question.contains("[TraceId] trace-7f3a9c"));
        assertTrue(question.contains("…（已截断）"));
        assertTrue(question.contains("仅使用只读工具"));

        String tiny = processor.buildInvestigationQuestion("BUG-20261224-0001", "标题", "P1", "DATA",
                "fixture/mall-pay", null, null, description, stack, "补充说明".repeat(100), 120);
        assertTrue(tiny.length() <= 120);

        String empty = processor.buildInvestigationQuestion("BUG-1", "标题", "P1", "DATA", "repo",
                "abc1234", null, null, null, null, 2000);
        assertTrue(empty.contains("（未提供）"));
        assertTrue(empty.contains("未关联") || empty.contains("abc1234"));
    }
}
