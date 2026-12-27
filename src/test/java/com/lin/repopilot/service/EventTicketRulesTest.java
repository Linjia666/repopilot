package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

class EventTicketRulesTest {

    private final EventTicketRules rules = new EventTicketRules();
    private final TicketTextProcessor textProcessor = mock(TicketTextProcessor.class);

    @Test
    void warnAndInfoAreNoise() {
        assertFalse(rules.decide("WARN", "EXCEPTION", "SomeException", true).createTicket());
        assertEquals(EventTicketRules.STATUS_NOISE, rules.decide("INFO", "ANOMALY", "DUP", true).status());
    }

    @Test
    void knownNoiseTypesAreNeverTicketed() {
        for (String type : EventTicketRules.NOISE_ERROR_TYPES) {
            assertEquals(EventTicketRules.STATUS_NOISE,
                    rules.decide("FATAL", "EXCEPTION", type, true).status());
        }
    }

    @Test
    void healthAndNoiseEventTypesAreNeverTicketed() {
        assertEquals(EventTicketRules.STATUS_NOISE,
                rules.decide("ERROR", "HEALTH", "SERVICE_DOWN", true).status());
        assertEquals(EventTicketRules.STATUS_NOISE,
                rules.decide("ERROR", "NOISE", "SOME", true).status());
    }

    @Test
    void unmappedServiceIsRecordedWithoutTicket() {
        EventTicketRules.Decision d = rules.decide("ERROR", "ANOMALY", "DUPLICATE_CREDIT", false);
        assertFalse(d.createTicket());
        assertEquals(EventTicketRules.STATUS_UNMAPPED, d.status());
        assertNull(d.priority());
    }

    @Test
    void errorExceptionMapsToP1Functional() {
        EventTicketRules.Decision d = rules.decide("ERROR", "EXCEPTION", "NullPointerException", true);
        assertTrue(d.createTicket());
        assertEquals(EventTicketRules.STATUS_TICKET_CREATED, d.status());
        assertEquals("P1", d.priority());
        assertEquals("FUNCTIONAL", d.bugType());
    }

    @Test
    void fatalAnomalyMapsToP0Data() {
        EventTicketRules.Decision d = rules.decide("FATAL", "ANOMALY", "DUPLICATE_CREDIT", true);
        assertTrue(d.createTicket());
        assertEquals("P0", d.priority());
        assertEquals("DATA", d.bugType());
    }

    @Test
    void stackFingerprintDelegatesToTicketTextProcessor() {
        when(textProcessor.fingerprint("stack")).thenReturn("fp-stack");
        assertEquals("fp-stack", rules.fingerprint("stack", textProcessor, "mall-pay", "DUP", "N-1"));
    }

    @Test
    void businessAnomalyFingerprintIsClassLevelAndMergesVolatileIds() {
        when(textProcessor.fingerprint(null)).thenReturn(null);
        String fp = rules.fingerprint(null, textProcessor, "mall-pay", "DUPLICATE_CREDIT", "N-1001");
        assertEquals(64, fp.length());
        assertEquals(fp, rules.fingerprint(null, textProcessor, "mall-pay", "DUPLICATE_CREDIT", "N-1001"));
        assertEquals(fp, rules.fingerprint(null, textProcessor, "mall-pay", "DUPLICATE_CREDIT", "N-1002"));
        assertNotEquals(fp, rules.fingerprint(null, textProcessor, "other-pay", "DUPLICATE_CREDIT", "N-1001"));
        assertNotEquals(fp, rules.fingerprint(null, textProcessor, "mall-pay", "RECONCILIATION_MISMATCH", "N-1001"));
    }

    @Test
    void mergeKeyIsDeterministicByServiceAndFingerprint() {
        String k1 = rules.mergeKey("mall-pay", "abc");
        assertEquals(k1, rules.mergeKey("mall-pay", "abc"));
        assertEquals(64, k1.length());
        assertNotEquals(k1, rules.mergeKey("other-pay", "abc"));
    }
}
