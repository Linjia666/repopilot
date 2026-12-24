package com.lin.repopilot.service;

import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.TicketInvestigation;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Lightweight DB reconciliation: polls INVESTIGATING tickets and advances them to WAITING_REVIEW
 * once their latest linked investigation task is CONCLUDED. Database state is the source of truth;
 * no message queue is involved, and re-running is idempotent because the transition is a
 * conditional UPDATE guarded by status and lock_version.
 */
@Component
public class TicketReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(TicketReconcileJob.class);
    private static final int BATCH_LIMIT = 200;

    private final BugTicketMapper ticketMapper;
    private final TicketInvestigationMapper investigationMapper;
    private final InvestigationTaskMapper taskMapper;
    private final TicketWorkflowService workflowService;

    public TicketReconcileJob(BugTicketMapper ticketMapper, TicketInvestigationMapper investigationMapper,
                              InvestigationTaskMapper taskMapper, TicketWorkflowService workflowService) {
        this.ticketMapper = ticketMapper;
        this.investigationMapper = investigationMapper;
        this.taskMapper = taskMapper;
        this.workflowService = workflowService;
    }

    @Scheduled(fixedDelayString = "${repopilot.ticket.reconcile-interval-ms:2000}")
    public void scheduled() {
        try {
            int moved = runOnce();
            if (moved > 0) {
                log.info("Ticket reconcile advanced {} ticket(s) to WAITING_REVIEW", moved);
            }
        } catch (Exception e) {
            log.warn("Ticket reconcile run failed: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Scans INVESTIGATING tickets with id-cursor pagination so a ticket whose task is still
     * running or failed early cannot starve later tickets beyond a single batch limit.
     */
    public int runOnce() {
        int moved = 0;
        long afterId = 0L;
        while (true) {
            List<BugTicket> batch = ticketMapper.findByStatusNotDeletedAfter(
                    TicketStateMachine.Status.INVESTIGATING.name(), afterId, BATCH_LIMIT);
            if (batch == null || batch.isEmpty()) {
                break;
            }
            for (BugTicket ticket : batch) {
                if (ticket.getId() != null && ticket.getId() > afterId) {
                    afterId = ticket.getId();
                }
                try {
                    TicketInvestigation latest = investigationMapper.findLatestByTicketId(ticket.getId());
                    if (latest == null) {
                        continue;
                    }
                    InvestigationTask task = taskMapper.findById(latest.getInvestigationTaskId());
                    if (task == null || !"CONCLUDED".equals(task.getStatus())) {
                        continue;
                    }
                    if (workflowService.applyInvestigationConcluded(ticket.getId(), task.getId())) {
                        moved++;
                    }
                } catch (Exception e) {
                    log.warn("Ticket reconcile skipped ticket {}: {}", ticket.getId(),
                            e.getClass().getSimpleName());
                }
            }
            if (batch.size() < BATCH_LIMIT) {
                break;
            }
        }
        return moved;
    }
}
