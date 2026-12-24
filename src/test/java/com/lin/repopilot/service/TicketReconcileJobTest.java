package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.TicketInvestigation;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TicketReconcileJobTest {

    private BugTicketMapper ticketMapper;
    private TicketInvestigationMapper investigationMapper;
    private InvestigationTaskMapper taskMapper;
    private TicketWorkflowService workflowService;
    private TicketReconcileJob job;

    @BeforeEach
    void setUp() {
        ticketMapper = mock(BugTicketMapper.class);
        investigationMapper = mock(TicketInvestigationMapper.class);
        taskMapper = mock(InvestigationTaskMapper.class);
        workflowService = mock(TicketWorkflowService.class);
        job = new TicketReconcileJob(ticketMapper, investigationMapper, taskMapper, workflowService);
    }

    @Test
    void advancesOnlyTicketsWhoseLatestTaskConcluded() {
        when(ticketMapper.findByStatusNotDeletedAfter("INVESTIGATING", 0L, 200))
                .thenReturn(List.of(ticket(1L), ticket(2L), ticket(3L), ticket(4L)));
        when(investigationMapper.findLatestByTicketId(1L)).thenReturn(relation(11L));
        when(taskMapper.findById(11L)).thenReturn(task(11L, "CONCLUDED"));
        when(workflowService.applyInvestigationConcluded(1L, 11L)).thenReturn(true);

        when(investigationMapper.findLatestByTicketId(2L)).thenReturn(relation(12L));
        when(taskMapper.findById(12L)).thenReturn(task(12L, "INVESTIGATING"));

        when(investigationMapper.findLatestByTicketId(3L)).thenReturn(null);

        when(investigationMapper.findLatestByTicketId(4L)).thenReturn(relation(14L));
        when(taskMapper.findById(14L)).thenReturn(task(14L, "CONCLUDED"));
        when(workflowService.applyInvestigationConcluded(4L, 14L)).thenReturn(false);

        assertEquals(1, job.runOnce());

        verify(workflowService).applyInvestigationConcluded(1L, 11L);
        verify(workflowService, never()).applyInvestigationConcluded(eq(2L), anyLong());
        verify(workflowService, never()).applyInvestigationConcluded(eq(3L), anyLong());
        verify(workflowService).applyInvestigationConcluded(4L, 14L);
    }

    @Test
    void isolatesPerTicketErrorsAndContinues() {
        when(ticketMapper.findByStatusNotDeletedAfter("INVESTIGATING", 0L, 200))
                .thenReturn(List.of(ticket(1L), ticket(2L)));
        when(investigationMapper.findLatestByTicketId(1L)).thenThrow(new RuntimeException("boom"));
        when(investigationMapper.findLatestByTicketId(2L)).thenReturn(relation(22L));
        when(taskMapper.findById(22L)).thenReturn(task(22L, "CONCLUDED"));
        when(workflowService.applyInvestigationConcluded(2L, 22L)).thenReturn(true);

        assertEquals(1, job.runOnce());
    }

    @Test
    void cursorPaginationScansBeyondFirstBatchWithoutStarvation() {
        List<BugTicket> firstBatch = new ArrayList<>();
        for (long id = 1; id <= 200; id++) {
            firstBatch.add(ticket(id));
        }
        when(ticketMapper.findByStatusNotDeletedAfter("INVESTIGATING", 0L, 200)).thenReturn(firstBatch);
        when(ticketMapper.findByStatusNotDeletedAfter("INVESTIGATING", 200L, 200))
                .thenReturn(List.of(ticket(201L)));
        when(ticketMapper.findByStatusNotDeletedAfter("INVESTIGATING", 201L, 200)).thenReturn(List.of());
        when(investigationMapper.findLatestByTicketId(201L)).thenReturn(relation(301L));
        when(taskMapper.findById(301L)).thenReturn(task(301L, "CONCLUDED"));
        when(workflowService.applyInvestigationConcluded(201L, 301L)).thenReturn(true);

        assertEquals(1, job.runOnce());

        verify(ticketMapper).findByStatusNotDeletedAfter("INVESTIGATING", 0L, 200);
        verify(ticketMapper).findByStatusNotDeletedAfter("INVESTIGATING", 200L, 200);
        verify(workflowService).applyInvestigationConcluded(201L, 301L);
    }

    @Test
    void scheduledSwallowsFailures() {
        when(ticketMapper.findByStatusNotDeletedAfter("INVESTIGATING", 0L, 200))
                .thenThrow(new RuntimeException("db down"));
        job.scheduled();
        verify(ticketMapper).findByStatusNotDeletedAfter("INVESTIGATING", 0L, 200);
    }

    @Test
    void scheduledRunsOnce() {
        when(ticketMapper.findByStatusNotDeletedAfter("INVESTIGATING", 0L, 200)).thenReturn(List.of());
        job.scheduled();
        assertEquals(0, job.runOnce());
    }

    private static BugTicket ticket(long id) {
        BugTicket ticket = new BugTicket();
        ticket.setId(id);
        ticket.setStatus("INVESTIGATING");
        return ticket;
    }

    private static TicketInvestigation relation(long taskId) {
        TicketInvestigation relation = new TicketInvestigation();
        relation.setId(taskId);
        relation.setInvestigationTaskId(taskId);
        return relation;
    }

    private static InvestigationTask task(long id, String status) {
        InvestigationTask task = new InvestigationTask();
        task.setId(id);
        task.setStatus(status);
        return task;
    }
}
