package com.lin.repopilot.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.KnowledgeEntryMapper;
import com.lin.repopilot.mapper.KnowledgeRefMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.TestQualitySummaryMapper;
import com.lin.repopilot.mapper.TicketCommentMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.mapper.TicketPatchDeliveryMapper;
import com.lin.repopilot.mapper.TicketPatchReviewMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

/** Shared Mockito wiring for Phase 11 knowledge service tests (no Spring context needed). */
final class KnowledgeServiceTestSupport {

    final KnowledgeEntryMapper entryMapper = mock(KnowledgeEntryMapper.class);
    final KnowledgeRefMapper refMapper = mock(KnowledgeRefMapper.class);
    final BugTicketMapper ticketMapper = mock(BugTicketMapper.class);
    final RepositoryMapper repositoryMapper = mock(RepositoryMapper.class);
    final InvestigationTaskMapper taskMapper = mock(InvestigationTaskMapper.class);
    final TicketInvestigationMapper investigationMapper = mock(TicketInvestigationMapper.class);
    final PatchSuggestionMapper patchMapper = mock(PatchSuggestionMapper.class);
    final PatchValidationMapper validationMapper = mock(PatchValidationMapper.class);
    final TicketPatchReviewMapper reviewMapper = mock(TicketPatchReviewMapper.class);
    final TicketPatchDeliveryMapper deliveryMapper = mock(TicketPatchDeliveryMapper.class);
    final TestQualitySummaryMapper testQualityMapper = mock(TestQualitySummaryMapper.class);
    final TicketCommentMapper commentMapper = mock(TicketCommentMapper.class);
    final TicketAuditService auditService = mock(TicketAuditService.class);
    final ObjectMapper objectMapper = new ObjectMapper();
    final TicketTextProcessor textProcessor;
    final TicketMutationLock ticketLock = new TicketMutationLock();
    final KnowledgeService service;

    KnowledgeServiceTestSupport() {
        AppProperties properties = new AppProperties();
        textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        service = new KnowledgeService(entryMapper, refMapper, ticketMapper, repositoryMapper, taskMapper,
                investigationMapper, patchMapper, validationMapper, reviewMapper, deliveryMapper,
                testQualityMapper, commentMapper, auditService, textProcessor, objectMapper, txManager, ticketLock);
    }
}
