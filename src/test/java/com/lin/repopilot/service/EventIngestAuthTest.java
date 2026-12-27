package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import org.junit.jupiter.api.Test;

class EventIngestAuthTest {

    @Test
    void missingConfigFailsClosed() {
        EventIngestAuth auth = new EventIngestAuth("");
        BizException e = assertThrows(BizException.class, () -> auth.require("anything"));
        assertEquals(ErrorCode.INGEST_NOT_CONFIGURED, e.errorCode());
    }

    @Test
    void blankTokenIsRejected() {
        EventIngestAuth auth = new EventIngestAuth("test-ingest-token");
        BizException e = assertThrows(BizException.class, () -> auth.require("   "));
        assertEquals(ErrorCode.EVENT_AUTH_FAILED, e.errorCode());
    }

    @Test
    void wrongTokenIsRejected() {
        EventIngestAuth auth = new EventIngestAuth("test-ingest-token");
        BizException e = assertThrows(BizException.class, () -> auth.require("wrong-token"));
        assertEquals(ErrorCode.EVENT_AUTH_FAILED, e.errorCode());
    }

    @Test
    void matchingTokenPasses() {
        EventIngestAuth auth = new EventIngestAuth("test-ingest-token");
        assertDoesNotThrow(() -> auth.require("test-ingest-token"));
    }
}
