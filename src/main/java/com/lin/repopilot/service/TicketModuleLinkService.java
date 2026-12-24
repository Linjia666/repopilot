package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.BusinessModuleMapper;
import com.lin.repopilot.mapper.TicketBusinessModuleMapper;
import com.lin.repopilot.model.dto.TicketDetailView;
import com.lin.repopilot.model.dto.TicketModuleLinkRequest;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.BusinessModule;
import com.lin.repopilot.model.entity.TicketBusinessModule;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket <-> business module affiliation. Linking never changes the ticket state machine or its
 * lock_version; both link and unlink are recorded in ticket_audit with from_state = to_state.
 */
@Service
public class TicketModuleLinkService {

    private final TicketBusinessModuleMapper linkMapper;
    private final BusinessModuleMapper moduleMapper;
    private final TicketService ticketService;
    private final TicketAuditService auditService;
    private final BusinessContextSupport support;
    private final TicketMutationLock ticketLock;
    private final RepositoryMutationLock repoLock;
    private final TransactionTemplate transactionTemplate;

    public TicketModuleLinkService(TicketBusinessModuleMapper linkMapper, BusinessModuleMapper moduleMapper,
                                   TicketService ticketService, TicketAuditService auditService,
                                   BusinessContextSupport support, TicketMutationLock ticketLock,
                                   RepositoryMutationLock repoLock, PlatformTransactionManager transactionManager) {
        this.linkMapper = linkMapper;
        this.moduleMapper = moduleMapper;
        this.ticketService = ticketService;
        this.auditService = auditService;
        this.support = support;
        this.ticketLock = ticketLock;
        this.repoLock = repoLock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public TicketDetailView linkModule(Long ticketId, TicketModuleLinkRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = support.requireActor(request.operator(), "操作者 operator");
        if (request.moduleId() == null) {
            throw invalid("参数 moduleId 不能为空");
        }
        Long moduleId = request.moduleId();
        synchronized (ticketLock) {
            synchronized (repoLock) {
                try {
                    transactionTemplate.executeWithoutResult(status -> {
                        BugTicket ticket = ticketService.requireActive(ticketId);
                        BusinessModule module = moduleMapper.findById(moduleId);
                        if (module == null) {
                            throw new BizException(ErrorCode.MODULE_NOT_FOUND, "业务模块不存在");
                        }
                        if (!ticket.getRepositoryId().equals(module.getRepositoryId())) {
                            throw invalid("工单与业务模块不属于同一仓库，不能关联");
                        }
                        if (linkMapper.countByTicketIdAndModuleId(ticketId, moduleId) > 0) {
                            return;
                        }
                        TicketBusinessModule link = new TicketBusinessModule();
                        link.setTicketId(ticketId);
                        link.setModuleId(moduleId);
                        link.setCreatedBy(operator);
                        linkMapper.insert(link);
                        auditService.record(ticketId, "BUSINESS_MODULE", moduleId, "MODULE_LINKED",
                                ticket.getStatus(), ticket.getStatus(), "HUMAN", operator,
                                BusinessContextSupport.detail(
                                        "moduleId", moduleId,
                                        "moduleName", module.getName(),
                                        "repositoryId", module.getRepositoryId(),
                                        "ticketStatus", ticket.getStatus()));
                    });
                } catch (DuplicateKeyException e) {
                    // Same (ticket, module) pair inserted concurrently: idempotent, no extra audit row.
                }
            }
        }
        return ticketService.getTicket(ticketId);
    }

    public TicketDetailView unlinkModule(Long ticketId, Long moduleId, String rawOperator) {
        String operator = support.requireActor(rawOperator, "操作者 operator");
        if (moduleId == null) {
            throw invalid("参数 moduleId 不能为空");
        }
        synchronized (ticketLock) {
            synchronized (repoLock) {
                transactionTemplate.executeWithoutResult(status -> {
                    BugTicket ticket = ticketService.requireActive(ticketId);
                    if (linkMapper.countByTicketIdAndModuleId(ticketId, moduleId) == 0) {
                        throw new BizException(ErrorCode.MODULE_NOT_FOUND, "工单未关联该业务模块");
                    }
                    BusinessModule module = moduleMapper.findById(moduleId);
                    String moduleName = module == null ? null : module.getName();
                    int rows = linkMapper.deleteByTicketIdAndModuleId(ticketId, moduleId);
                    if (rows != 1) {
                        throw new BizException(ErrorCode.MODULE_NOT_FOUND, "工单未关联该业务模块");
                    }
                    auditService.record(ticketId, "BUSINESS_MODULE", moduleId, "MODULE_UNLINKED",
                            ticket.getStatus(), ticket.getStatus(), "HUMAN", operator,
                            BusinessContextSupport.detail(
                                    "moduleId", moduleId,
                                    "moduleName", moduleName,
                                    "ticketStatus", ticket.getStatus()));
                });
            }
        }
        return ticketService.getTicket(ticketId);
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }
}
