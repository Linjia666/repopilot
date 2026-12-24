package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BusinessModuleMapper;
import com.lin.repopilot.mapper.TicketBusinessModuleMapper;
import com.lin.repopilot.model.dto.TicketModuleLinkRequest;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.BusinessModule;
import com.lin.repopilot.model.entity.TicketBusinessModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class TicketModuleLinkServiceTest {

    private static final long TICKET_ID = 1L;
    private static final long REPO_ID = 13L;
    private static final long MODULE_ID = 30L;

    private TicketBusinessModuleMapper linkMapper;
    private BusinessModuleMapper moduleMapper;
    private TicketService ticketService;
    private TicketAuditService auditService;
    private TicketModuleLinkService service;

    @BeforeEach
    void setUp() {
        linkMapper = mock(TicketBusinessModuleMapper.class);
        moduleMapper = mock(BusinessModuleMapper.class);
        ticketService = mock(TicketService.class);
        auditService = mock(TicketAuditService.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        AppProperties properties = new AppProperties();
        TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        BusinessContextSupport support = new BusinessContextSupport(textProcessor,
                mock(com.lin.repopilot.mapper.SnapshotMapper.class),
                mock(com.lin.repopilot.mapper.IndexJobMapper.class),
                mock(com.lin.repopilot.mapper.CodeSymbolMapper.class));
        service = new TicketModuleLinkService(linkMapper, moduleMapper, ticketService, auditService, support,
                new TicketMutationLock(), new RepositoryMutationLock(), txManager);
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket());
        when(moduleMapper.findById(MODULE_ID)).thenReturn(module(REPO_ID));
    }

    @Test
    void linkWritesLinkAndAuditWithoutChangingStateOrVersion() {
        when(linkMapper.countByTicketIdAndModuleId(TICKET_ID, MODULE_ID)).thenReturn(0);
        when(linkMapper.insert(any(TicketBusinessModule.class))).thenReturn(1);

        service.linkModule(TICKET_ID, new TicketModuleLinkRequest(MODULE_ID, "taylor"));

        verify(linkMapper).insert(any(TicketBusinessModule.class));
        verify(auditService).record(eq(TICKET_ID), eq("BUSINESS_MODULE"), eq(MODULE_ID), eq("MODULE_LINKED"),
                eq("FIXING"), eq("FIXING"), eq("HUMAN"), eq("taylor"), anyMap());
        verify(ticketService).getTicket(TICKET_ID);
    }

    @Test
    void repeatedLinkIsIdempotentAndWritesNoSecondAudit() {
        when(linkMapper.countByTicketIdAndModuleId(TICKET_ID, MODULE_ID)).thenReturn(1);
        service.linkModule(TICKET_ID, new TicketModuleLinkRequest(MODULE_ID, "taylor"));
        verify(linkMapper, never()).insert(any());
        verify(auditService, never()).record(any(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    @Test
    void linkRejectsCrossRepositoryAndMissingModuleAndDeletedTicket() {
        when(moduleMapper.findById(MODULE_ID)).thenReturn(module(99L));
        BizException cross = assertThrows(BizException.class,
                () -> service.linkModule(TICKET_ID, new TicketModuleLinkRequest(MODULE_ID, "taylor")));
        assertEquals(ErrorCode.INVALID_PARAMETER, cross.errorCode());

        when(moduleMapper.findById(MODULE_ID)).thenReturn(null);
        BizException missing = assertThrows(BizException.class,
                () -> service.linkModule(TICKET_ID, new TicketModuleLinkRequest(MODULE_ID, "taylor")));
        assertEquals(ErrorCode.MODULE_NOT_FOUND, missing.errorCode());

        when(ticketService.requireActive(TICKET_ID))
                .thenThrow(new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在"));
        BizException deleted = assertThrows(BizException.class,
                () -> service.linkModule(TICKET_ID, new TicketModuleLinkRequest(MODULE_ID, "taylor")));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, deleted.errorCode());
    }

    @Test
    void linkValidatesRequestAndOperator() {
        BizException noBody = assertThrows(BizException.class, () -> service.linkModule(TICKET_ID, null));
        assertEquals(ErrorCode.INVALID_PARAMETER, noBody.errorCode());
        BizException noModule = assertThrows(BizException.class,
                () -> service.linkModule(TICKET_ID, new TicketModuleLinkRequest(null, "taylor")));
        assertEquals(ErrorCode.INVALID_PARAMETER, noModule.errorCode());
        BizException noOp = assertThrows(BizException.class,
                () -> service.linkModule(TICKET_ID, new TicketModuleLinkRequest(MODULE_ID, " ")));
        assertEquals(ErrorCode.INVALID_PARAMETER, noOp.errorCode());
    }

    @Test
    void unlinkDeletesAndAuditsOrReturnsNotFound() {
        when(linkMapper.countByTicketIdAndModuleId(TICKET_ID, MODULE_ID)).thenReturn(1);
        when(linkMapper.deleteByTicketIdAndModuleId(TICKET_ID, MODULE_ID)).thenReturn(1);
        service.unlinkModule(TICKET_ID, MODULE_ID, "taylor");
        verify(auditService).record(eq(TICKET_ID), eq("BUSINESS_MODULE"), eq(MODULE_ID), eq("MODULE_UNLINKED"),
                eq("FIXING"), eq("FIXING"), eq("HUMAN"), eq("taylor"), anyMap());

        when(linkMapper.countByTicketIdAndModuleId(TICKET_ID, 31L)).thenReturn(0);
        BizException e = assertThrows(BizException.class, () -> service.unlinkModule(TICKET_ID, 31L, "taylor"));
        assertEquals(ErrorCode.MODULE_NOT_FOUND, e.errorCode());
        assertEquals(404, e.errorCode().httpStatus());
    }

    @Test
    void concurrentDuplicateLinkIsSwallowedAsIdempotent() {
        when(linkMapper.countByTicketIdAndModuleId(TICKET_ID, MODULE_ID)).thenReturn(0);
        when(linkMapper.insert(any())).thenThrow(new DuplicateKeyException("dup"));
        service.linkModule(TICKET_ID, new TicketModuleLinkRequest(MODULE_ID, "taylor"));
        verify(auditService, never()).record(any(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    private static BugTicket ticket() {
        BugTicket t = new BugTicket();
        t.setId(TICKET_ID);
        t.setRepositoryId(REPO_ID);
        t.setStatus("FIXING");
        t.setLockVersion(3);
        return t;
    }

    private static BusinessModule module(Long repoId) {
        BusinessModule m = new BusinessModule();
        m.setId(MODULE_ID);
        m.setRepositoryId(repoId);
        m.setName("支付回调");
        return m;
    }
}
