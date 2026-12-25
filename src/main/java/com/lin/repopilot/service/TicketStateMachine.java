package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;

/**
 * Pure, side-effect-free ticket state machine. All status transitions go through
 * {@link #next(Status, Action)}; services persist the result with a conditional UPDATE
 * (status + lock_version) and write the audit row in the same transaction. The full seven-state
 * set is declared here; only the actions implemented in the current phase are exposed as
 * endpoints.
 */
public final class TicketStateMachine {

    public enum Status {
        OPEN,
        INVESTIGATING,
        WAITING_REVIEW,
        FIXING,
        VERIFYING,
        RESOLVED,
        REJECTED
    }

    public enum Action {
        START_INVESTIGATION,
        INVESTIGATION_CONCLUDED,
        CONFIRM_ROOT_CAUSE,
        REINVESTIGATE,
        REJECT,
        PATCH_APPROVED,
        PATCH_REJECTED,
        PATCH_REWORK_REQUESTED,
        PATCH_DELIVERED
    }

    private TicketStateMachine() {
    }

    public static Status next(Status current, Action action) {
        if (action == null) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "状态动作不能为空");
        }
        if (current == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "工单当前状态为空");
        }
        return switch (action) {
            case START_INVESTIGATION -> switch (current) {
                case OPEN, INVESTIGATING -> Status.INVESTIGATING;
                default -> throw illegal(current, action);
            };
            case INVESTIGATION_CONCLUDED -> require(current, Status.INVESTIGATING, Status.WAITING_REVIEW, action);
            case CONFIRM_ROOT_CAUSE -> require(current, Status.WAITING_REVIEW, Status.FIXING, action);
            case REINVESTIGATE -> require(current, Status.WAITING_REVIEW, Status.INVESTIGATING, action);
            case REJECT -> switch (current) {
                case OPEN, INVESTIGATING, WAITING_REVIEW -> Status.REJECTED;
                default -> throw illegal(current, action);
            };
            case PATCH_APPROVED -> require(current, Status.FIXING, Status.VERIFYING, action);
            case PATCH_REJECTED -> require(current, Status.FIXING, Status.FIXING, action);
            case PATCH_REWORK_REQUESTED -> require(current, Status.FIXING, Status.WAITING_REVIEW, action);
            case PATCH_DELIVERED -> require(current, Status.VERIFYING, Status.RESOLVED, action);
        };
    }

    public static Status parse(String value) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "工单状态为空");
        }
        try {
            return Status.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "工单状态值不合法：" + value);
        }
    }

    private static Status require(Status current, Status expected, Status target, Action action) {
        if (current != expected) {
            throw illegal(current, action);
        }
        return target;
    }

    private static BizException illegal(Status current, Action action) {
        return new BizException(ErrorCode.INVALID_STATE_TRANSITION,
                "工单当前状态 " + current + " 不允许执行动作 " + action + "（非法状态迁移）");
    }
}
