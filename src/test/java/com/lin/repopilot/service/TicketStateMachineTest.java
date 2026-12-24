package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.service.TicketStateMachine.Action;
import com.lin.repopilot.service.TicketStateMachine.Status;
import org.junit.jupiter.api.Test;

class TicketStateMachineTest {

    @Test
    void allowsOnlyDeclaredTransitions() {
        assertEquals(Status.INVESTIGATING, TicketStateMachine.next(Status.OPEN, Action.START_INVESTIGATION));
        assertEquals(Status.INVESTIGATING, TicketStateMachine.next(Status.INVESTIGATING, Action.START_INVESTIGATION));
        assertEquals(Status.WAITING_REVIEW, TicketStateMachine.next(Status.INVESTIGATING, Action.INVESTIGATION_CONCLUDED));
        assertEquals(Status.FIXING, TicketStateMachine.next(Status.WAITING_REVIEW, Action.CONFIRM_ROOT_CAUSE));
        assertEquals(Status.INVESTIGATING, TicketStateMachine.next(Status.WAITING_REVIEW, Action.REINVESTIGATE));
        assertEquals(Status.REJECTED, TicketStateMachine.next(Status.OPEN, Action.REJECT));
        assertEquals(Status.REJECTED, TicketStateMachine.next(Status.INVESTIGATING, Action.REJECT));
        assertEquals(Status.REJECTED, TicketStateMachine.next(Status.WAITING_REVIEW, Action.REJECT));
    }

    @Test
    void rejectsEveryIllegalTransitionWithInvalidStateTransition() {
        assertIllegal(Status.OPEN, Action.INVESTIGATION_CONCLUDED);
        assertIllegal(Status.OPEN, Action.CONFIRM_ROOT_CAUSE);
        assertIllegal(Status.OPEN, Action.REINVESTIGATE);
        assertIllegal(Status.INVESTIGATING, Action.CONFIRM_ROOT_CAUSE);
        assertIllegal(Status.INVESTIGATING, Action.REINVESTIGATE);
        assertIllegal(Status.WAITING_REVIEW, Action.START_INVESTIGATION);
        assertIllegal(Status.WAITING_REVIEW, Action.INVESTIGATION_CONCLUDED);
        for (Action action : Action.values()) {
            assertIllegal(Status.FIXING, action);
            assertIllegal(Status.VERIFYING, action);
            assertIllegal(Status.RESOLVED, action);
            assertIllegal(Status.REJECTED, action);
        }
    }

    @Test
    void illegalTransitionMessageNamesStateAndAction() {
        BizException e = assertThrows(BizException.class,
                () -> TicketStateMachine.next(Status.OPEN, Action.CONFIRM_ROOT_CAUSE));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, e.errorCode());
        assertTrue(e.getMessage().contains("OPEN"));
        assertTrue(e.getMessage().contains("CONFIRM_ROOT_CAUSE"));
    }

    @Test
    void rejectsNullInputs() {
        BizException nullAction = assertThrows(BizException.class,
                () -> TicketStateMachine.next(Status.OPEN, null));
        assertEquals(ErrorCode.INVALID_PARAMETER, nullAction.errorCode());
        BizException nullState = assertThrows(BizException.class,
                () -> TicketStateMachine.next(null, Action.REJECT));
        assertEquals(ErrorCode.INTERNAL_ERROR, nullState.errorCode());
    }

    @Test
    void parsesKnownStatusesAndRejectsUnknownOnes() {
        assertEquals(Status.WAITING_REVIEW, TicketStateMachine.parse("WAITING_REVIEW"));
        BizException invalid = assertThrows(BizException.class, () -> TicketStateMachine.parse("DELETED"));
        assertEquals(ErrorCode.INTERNAL_ERROR, invalid.errorCode());
        BizException empty = assertThrows(BizException.class, () -> TicketStateMachine.parse(" "));
        assertEquals(ErrorCode.INTERNAL_ERROR, empty.errorCode());
    }

    private static void assertIllegal(Status status, Action action) {
        BizException e = assertThrows(BizException.class, () -> TicketStateMachine.next(status, action));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, e.errorCode());
    }
}
