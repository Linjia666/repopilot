package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.CloneJobMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.entity.RepositoryEntity;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class RepositoryServiceTicketGuardTest {

    private static final long REPO_ID = 13L;

    private RepositoryMapper repositoryMapper;
    private SnapshotMapper snapshotMapper;
    private CloneJobMapper cloneJobMapper;
    private IndexJobMapper indexJobMapper;
    private InvestigationTaskMapper investigationTaskMapper;
    private BugTicketMapper bugTicketMapper;
    private RepositoryService service;

    @BeforeEach
    void setUp() {
        repositoryMapper = mock(RepositoryMapper.class);
        snapshotMapper = mock(SnapshotMapper.class);
        cloneJobMapper = mock(CloneJobMapper.class);
        indexJobMapper = mock(IndexJobMapper.class);
        investigationTaskMapper = mock(InvestigationTaskMapper.class);
        bugTicketMapper = mock(BugTicketMapper.class);
        service = new RepositoryService(repositoryMapper, snapshotMapper, cloneJobMapper, indexJobMapper,
                investigationTaskMapper, bugTicketMapper, mock(UrlValidator.class), mock(GitHubApiClient.class),
                new AppProperties(), mock(ThreadPoolTaskExecutor.class), mock(CloneWorker.class),
                mock(WorkspaceManager.class), new RepositoryMutationLock());
        RepositoryEntity repo = new RepositoryEntity();
        repo.setId(REPO_ID);
        repo.setOwner("fixture");
        repo.setName("mall-pay");
        repo.setFullName("fixture/mall-pay");
        when(repositoryMapper.findById(REPO_ID)).thenReturn(repo);
        when(snapshotMapper.findByRepositoryId(REPO_ID)).thenReturn(List.of());
    }

    @Test
    void deleteRepositoryRejectedWhenActiveTicketsExist() {
        when(bugTicketMapper.countByRepositoryId(REPO_ID)).thenReturn(2);
        when(bugTicketMapper.countByRepositoryIdAndNotDeleted(REPO_ID)).thenReturn(2);

        BizException e = assertBlocked();

        assertEquals(ErrorCode.TICKET_EXISTS, e.errorCode());
        assertTrue(e.getMessage().contains("2 个缺陷工单"));
        verify(repositoryMapper, never()).deleteById(REPO_ID);
    }

    @Test
    void deleteRepositoryRejectedWhenOnlySoftDeletedTicketsRemain() {
        when(bugTicketMapper.countByRepositoryId(REPO_ID)).thenReturn(3);
        when(bugTicketMapper.countByRepositoryIdAndNotDeleted(REPO_ID)).thenReturn(1);

        BizException e = assertBlocked();

        assertEquals(ErrorCode.TICKET_EXISTS, e.errorCode());
        assertTrue(e.getMessage().contains("已逻辑删除 2 个"));
        verify(repositoryMapper, never()).deleteById(REPO_ID);
    }

    @Test
    void deleteRepositoryProceedsWhenNoTicketsAndNoActiveJobs() {
        when(bugTicketMapper.countByRepositoryId(REPO_ID)).thenReturn(0);
        when(cloneJobMapper.findActiveByRepositoryId(REPO_ID)).thenReturn(null);
        when(indexJobMapper.findActiveByRepositoryId(REPO_ID)).thenReturn(null);
        when(investigationTaskMapper.findActiveByRepositoryId(REPO_ID)).thenReturn(null);
        when(repositoryMapper.deleteById(REPO_ID)).thenReturn(1);

        service.deleteRepository(REPO_ID);

        verify(repositoryMapper).deleteById(REPO_ID);
        verify(bugTicketMapper, never()).countByRepositoryIdAndNotDeleted(REPO_ID);
    }

    private BizException assertBlocked() {
        return assertThrows(BizException.class, () -> service.deleteRepository(REPO_ID));
    }
}
