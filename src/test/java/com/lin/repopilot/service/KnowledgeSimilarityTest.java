package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.KnowledgeEntryMapper;
import com.lin.repopilot.model.dto.KnowledgeEntryView;
import com.lin.repopilot.model.dto.KnowledgeSearchResultView;
import com.lin.repopilot.model.dto.SimilarKnowledgeItemView;
import com.lin.repopilot.model.dto.SimilarKnowledgeView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.KnowledgeEntry;
import com.lin.repopilot.model.entity.RepositoryEntity;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class KnowledgeSimilarityTest {

    private static final long TICKET_ID = 1L;
    private static final long REPO_ID = 13L;
    private static final String FP = "a".repeat(64);
    private static final String OTHER_FP = "b".repeat(64);

    private KnowledgeServiceTestSupport s;
    private BugTicket ticket;

    @BeforeEach
    void setUp() {
        s = new KnowledgeServiceTestSupport();
        ticket = new BugTicket();
        ticket.setId(TICKET_ID);
        ticket.setTicketNo("BUG-20261224-0001");
        ticket.setTitle("支付回调重复通知导致重复入账");
        ticket.setDescription("notifyId 重复通知时 PayCallbackService 没有幂等校验");
        ticket.setStatus("FIXING");
        ticket.setRepositoryId(REPO_ID);
        ticket.setErrorFingerprint(FP);
        when(s.ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        RepositoryEntity repo = new RepositoryEntity();
        repo.setId(REPO_ID);
        repo.setFullName("fixture/mall-pay");
        when(s.repositoryMapper.findById(REPO_ID)).thenReturn(repo);
    }

    @Test
    void extractSplitsCamelCaseDropsStopWordsAndCapsAtEight() {
        List<String> keywords = KnowledgeKeywordExtractor.extract(
                "PayCallbackService handle notifyId 支付回调重复通知 的问题 for the error 12");
        assertTrue(keywords.contains("PayCallbackService"));
        assertTrue(keywords.contains("Pay"));
        assertTrue(keywords.contains("Callback"));
        assertTrue(keywords.contains("notifyId"));
        assertTrue(keywords.contains("notify"));
        assertFalse(keywords.contains("error"));
        assertFalse(keywords.contains("the"));
        assertFalse(keywords.contains("12"));
        assertFalse(keywords.contains("问题"));
        assertTrue(keywords.size() <= KnowledgeKeywordExtractor.MAX_KEYWORDS);
        assertTrue(keywords.stream().noneMatch(k -> k.length() > KnowledgeKeywordExtractor.MAX_KEYWORD_CHARS));
        assertEquals(List.of(), KnowledgeKeywordExtractor.extract("   "));
        assertEquals(List.of(), KnowledgeKeywordExtractor.extract(null));
    }

    @Test
    void scoreWeightsFingerprintAndKeywordFields() {
        KnowledgeKeywordExtractor.MatchScore both = KnowledgeKeywordExtractor.score(
                FP, List.of("幂等", "notify"), FP,
                "支付回调幂等修复", "notifyId 重复通知", "", "");
        assertTrue(both.fingerprintMatched());
        assertEquals(2, both.keywordHitCount());
        assertEquals(3 + 1, both.keywordScore());
        assertEquals(KnowledgeKeywordExtractor.MATCH_BOTH, both.matchType());
        assertTrue(both.eligible());

        KnowledgeKeywordExtractor.MatchScore bodyOnly = KnowledgeKeywordExtractor.score(
                null, List.of("幂等"), null, "标题", "正文含幂等", "", "");
        assertEquals(1, bodyOnly.keywordScore());
        assertEquals(KnowledgeKeywordExtractor.MATCH_KEYWORD, bodyOnly.matchType());

        KnowledgeKeywordExtractor.MatchScore fpOnly = KnowledgeKeywordExtractor.score(
                FP, List.of("不存在"), FP, "标题", "正文", "", "");
        assertTrue(fpOnly.fingerprintMatched());
        assertEquals(0, fpOnly.keywordHitCount());
        assertEquals(KnowledgeKeywordExtractor.MATCH_FINGERPRINT, fpOnly.matchType());

        KnowledgeKeywordExtractor.MatchScore none = KnowledgeKeywordExtractor.score(
                FP, List.of("无关"), OTHER_FP, "标题", "正文", "", "");
        assertFalse(none.eligible());
        assertEquals(KnowledgeKeywordExtractor.MATCH_NONE, none.matchType());
    }

    @Test
    void scoreFingerprintMatchIsCaseInsensitive() {
        KnowledgeKeywordExtractor.MatchScore score = KnowledgeKeywordExtractor.score(
                FP, List.of(), FP.toUpperCase(), "标题", "正文", "", "");
        assertTrue(score.fingerprintMatched());
        assertEquals(KnowledgeKeywordExtractor.MATCH_FINGERPRINT, score.matchType());
    }

    @Test
    void similarRedactsSecretsFromTicketKeywordsAndExplicitSearchKeywords() {
        ticket.setErrorFingerprint(null);
        ticket.setTitle("支付回调幂等 token=ghp_ABCDEFGHIJKLMNOPQRSTUVWX12");
        ticket.setDescription("notifyId 重复通知");
        when(s.entryMapper.searchPublishedCandidates(eq(REPO_ID), eq(TICKET_ID), isNull(), anyList(), eq(200)))
                .thenReturn(List.of());

        SimilarKnowledgeView view = s.service.similarForTicket(TICKET_ID, 5);

        String keywordsText = String.join("|", view.keywords());
        assertFalse(keywordsText.contains("ghp_ABCDEFGHIJKLMNOPQRSTUVWX12"));
        assertTrue(keywordsText.contains("gh***12"));

        KnowledgeSearchResultView result = s.service.searchPublished(
                "token=ghp_ABCDEFGHIJKLMNOPQRSTUVWX12 幂等", null, null, 5);
        String explicitText = String.join("|", result.keywords());
        assertFalse(explicitText.contains("ghp_ABCDEFGHIJKLMNOPQRSTUVWX12"));
        assertTrue(explicitText.contains("gh***12"));
    }

    @Test
    void similarNeverPadsWhenNeitherFingerprintNorKeywordExists() {
        ticket.setErrorFingerprint(null);
        ticket.setTitle("的 了 和");
        ticket.setDescription("问题 修复 异常");

        SimilarKnowledgeView view = s.service.similarForTicket(TICKET_ID, 5);

        assertFalse(view.fingerprintPresent());
        assertTrue(view.items().isEmpty());
        assertEquals(0, view.keywordCount());
        verify(s.entryMapper, never()).searchPublishedCandidates(any(), any(), any(), anyList(), anyInt());
    }

    @Test
    void similarQueriesSameRepoExcludesSelfAndFiltersDraftAndIneligible() {
        KnowledgeEntry fpMatch = published(10L, FP, "旧知识", "旧根因", LocalDateTime.of(2026, 12, 1, 10, 0));
        KnowledgeEntry keywordMatch = published(11L, OTHER_FP, "支付回调幂等修复",
                "notifyId 重复通知幂等", LocalDateTime.of(2026, 12, 2, 10, 0));
        KnowledgeEntry draft = published(12L, FP, "草稿不该出现", "支付回调幂等", LocalDateTime.of(2026, 12, 3, 10, 0));
        draft.setStatus("DRAFT");
        KnowledgeEntry unrelated = published(13L, OTHER_FP, "完全无关", "无命中", LocalDateTime.of(2026, 12, 4, 10, 0));
        when(s.entryMapper.searchPublishedCandidates(eq(REPO_ID), eq(TICKET_ID), eq(FP), anyList(), eq(200)))
                .thenReturn(List.of(draft, unrelated, keywordMatch, fpMatch));

        SimilarKnowledgeView view = s.service.similarForTicket(TICKET_ID, 5);

        assertTrue(view.fingerprintPresent());
        assertEquals(FP, view.errorFingerprint());
        assertEquals(2, view.items().size());
        assertEquals(10L, view.items().get(0).id());
        assertEquals(KnowledgeKeywordExtractor.MATCH_FINGERPRINT, view.items().get(0).matchType());
        assertEquals(11L, view.items().get(1).id());
        assertEquals(KnowledgeKeywordExtractor.MATCH_KEYWORD, view.items().get(1).matchType());
        assertEquals("BUG-20261224-0001", view.items().get(0).sourceTicketNo());
    }

    @Test
    void similarRanksByKeywordScoreThenPublishedAtThenIdAndAppliesLimit() {
        ticket.setErrorFingerprint(null);
        ticket.setTitle("幂等 notify");
        KnowledgeEntry highScore = published(21L, OTHER_FP, "幂等 notify 双命中", "正文",
                LocalDateTime.of(2026, 12, 1, 10, 0));
        KnowledgeEntry lowScore = published(22L, OTHER_FP, "标题", "正文含 notify", LocalDateTime.of(2026, 12, 9, 10, 0));
        KnowledgeEntry tieNewer = published(23L, OTHER_FP, "幂等", "正文", LocalDateTime.of(2026, 12, 5, 10, 0));
        KnowledgeEntry tieOlder = published(24L, OTHER_FP, "幂等", "正文", LocalDateTime.of(2026, 12, 4, 10, 0));
        KnowledgeEntry sameTimeLowId = published(26L, OTHER_FP, "幂等", "正文", LocalDateTime.of(2026, 12, 6, 10, 0));
        KnowledgeEntry sameTimeHighId = published(27L, OTHER_FP, "幂等", "正文", LocalDateTime.of(2026, 12, 6, 10, 0));
        when(s.entryMapper.searchPublishedCandidates(eq(REPO_ID), eq(TICKET_ID), isNull(), anyList(), eq(200)))
                .thenReturn(List.of(lowScore, tieOlder, highScore, tieNewer, sameTimeLowId, sameTimeHighId));

        SimilarKnowledgeView view = s.service.similarForTicket(TICKET_ID, 5);

        assertEquals(5, view.items().size());
        // Order: keyword score desc, then publishedAt desc, then id desc (27 before 26), limit 5
        // cuts the body-only score-1 entries.
        assertEquals(List.of(21L, 27L, 26L, 23L, 24L),
                view.items().stream().map(SimilarKnowledgeItemView::id).toList());
        assertEquals(6, view.items().get(0).keywordScore());
        assertEquals(3, view.items().get(1).keywordScore());
        assertEquals(3, view.items().get(2).keywordScore());
        assertEquals(3, view.items().get(3).keywordScore());
        assertEquals(3, view.items().get(4).keywordScore());
    }

    @Test
    void similarFingerprintMatchStaysFirstEvenWithZeroKeywordScore() {
        KnowledgeEntry fpMatch = published(30L, FP, "完全不同的标题", "完全不同的正文",
                LocalDateTime.of(2026, 1, 1, 10, 0));
        KnowledgeEntry keywordHeavy = published(31L, OTHER_FP, "支付回调重复通知 幂等 notifyId",
                "支付回调重复通知 幂等 notifyId", LocalDateTime.of(2026, 12, 20, 10, 0));
        when(s.entryMapper.searchPublishedCandidates(eq(REPO_ID), eq(TICKET_ID), eq(FP), anyList(), eq(200)))
                .thenReturn(List.of(keywordHeavy, fpMatch));

        SimilarKnowledgeView view = s.service.similarForTicket(TICKET_ID, 5);

        assertEquals(2, view.items().size());
        assertEquals(30L, view.items().get(0).id());
        assertTrue(view.items().get(0).fingerprintMatched());
        assertEquals(KnowledgeKeywordExtractor.MATCH_FINGERPRINT, view.items().get(0).matchType());
        assertEquals(0, view.items().get(0).keywordScore());
    }

    @Test
    void similarExcerptIsBoundedTo300Chars() {
        KnowledgeEntry entry = published(40L, FP, "标题", "根".repeat(600), LocalDateTime.of(2026, 12, 1, 10, 0));
        when(s.entryMapper.searchPublishedCandidates(eq(REPO_ID), eq(TICKET_ID), eq(FP), anyList(), eq(200)))
                .thenReturn(List.of(entry));

        SimilarKnowledgeView view = s.service.similarForTicket(TICKET_ID, 5);

        SimilarKnowledgeItemView item = view.items().get(0);
        assertTrue(item.rootCauseExcerpt().length() <= 300);
        assertTrue(item.rootCauseExcerpt().endsWith("…（已截断）"));
        assertEquals("", item.fixSummaryExcerpt());
    }

    @Test
    void similarRejectsBadLimitMissingTicketAndNullFingerprintIsNotError() {
        assertThrows(BizException.class, () -> s.service.similarForTicket(TICKET_ID, 0));
        assertThrows(BizException.class, () -> s.service.similarForTicket(TICKET_ID, 21));
        when(s.ticketMapper.findById(999L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> s.service.similarForTicket(999L, 5));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, missing.errorCode());

        ticket.setErrorFingerprint(null);
        ticket.setTitle("支付回调幂等");
        ticket.setDescription("notifyId");
        when(s.entryMapper.searchPublishedCandidates(eq(REPO_ID), eq(TICKET_ID), isNull(), anyList(), eq(200)))
                .thenReturn(List.of(published(50L, OTHER_FP, "支付回调幂等", "notifyId", LocalDateTime.now())));
        SimilarKnowledgeView view = s.service.similarForTicket(TICKET_ID, 5);
        assertFalse(view.fingerprintPresent());
        assertEquals(1, view.items().size());
        assertEquals(KnowledgeKeywordExtractor.MATCH_KEYWORD, view.items().get(0).matchType());
    }

    @Test
    void searchPublishedReturnsEmptyWithoutAnyCriteriaAndValidatesInputs() {
        KnowledgeSearchResultView empty = s.service.searchPublished("  ", null, null, 5);
        assertFalse(empty.fingerprintProvided());
        assertTrue(empty.items().isEmpty());
        verify(s.entryMapper, never()).searchPublishedCandidates(any(), any(), any(), anyList(), anyInt());

        BizException badLimit = assertThrows(BizException.class,
                () -> s.service.searchPublished("幂等", null, null, 0));
        assertEquals(ErrorCode.INVALID_PARAMETER, badLimit.errorCode());
        BizException badFp = assertThrows(BizException.class,
                () -> s.service.searchPublished("幂等", "xyz", null, 5));
        assertEquals(ErrorCode.INVALID_PARAMETER, badFp.errorCode());
        assertTrue(badFp.getMessage().contains("64 位十六进制"));
    }

    @Test
    void searchPublishedNormalizesFingerprintAndOnlyReturnsEligiblePublished() {
        when(s.entryMapper.searchPublishedCandidates(isNull(), isNull(), eq(FP), anyList(), eq(200)))
                .thenReturn(List.of(published(60L, FP, "标题", "正文", LocalDateTime.of(2026, 12, 1, 10, 0))));

        KnowledgeSearchResultView result = s.service.searchPublished(null, "  " + FP.toUpperCase() + " ", null, 5);

        assertTrue(result.fingerprintProvided());
        assertEquals(FP, result.errorFingerprint());
        assertEquals(1, result.items().size());
        assertEquals(60L, result.items().get(0).id());
        assertTrue(result.items().get(0).status().equals("PUBLISHED"));
    }

    @Test
    void searchPublishedSkipsDraftEvenIfMapperReturnsIt() {
        KnowledgeEntry draft = published(70L, FP, "标题", "正文", LocalDateTime.now());
        draft.setStatus("DRAFT");
        when(s.entryMapper.searchPublishedCandidates(isNull(), isNull(), eq(FP), anyList(), eq(200)))
                .thenReturn(List.of(draft));

        KnowledgeSearchResultView result = s.service.searchPublished(null, FP, null, 5);

        assertTrue(result.items().isEmpty());
    }

    @Test
    void candidateSqlEnforcesPublishedSameRepoExcludeSelfAndFingerprintOrKeyword() throws Exception {
        Method method = KnowledgeEntryMapper.class.getMethod("searchPublishedCandidates",
                Long.class, Long.class, String.class, List.class, int.class);
        String sql = String.join(" ", method.getAnnotation(Select.class).value());
        assertTrue(sql.contains("status = 'PUBLISHED'"));
        assertTrue(sql.contains("repository_id = #{repositoryId}"));
        assertTrue(sql.contains("source_ticket_id &lt;&gt; #{excludeTicketId}"));
        assertTrue(sql.contains("error_fingerprint = #{fingerprint}"));
        assertTrue(sql.contains("LOCATE(#{kw}, title)"));
        assertTrue(sql.contains("AND 1 = 0"));
        assertTrue(sql.contains("(error_fingerprint = #{fingerprint}) DESC"));
        assertTrue(sql.contains("LIMIT #{limit}"));
    }

    @Test
    void managementListSqlCanSeeDraftsButCandidateSqlNeverDoes() throws Exception {
        Method findPage = KnowledgeEntryMapper.class.getMethod("findPage",
                String.class, Long.class, String.class, long.class, int.class);
        String pageSql = String.join(" ", findPage.getAnnotation(Select.class).value());
        assertTrue(pageSql.contains("status = #{status}"));
        assertFalse(pageSql.contains("status = 'PUBLISHED'"));
    }

    private static KnowledgeEntry published(Long id, String fp, String title, String rootCause, LocalDateTime at) {
        KnowledgeEntry e = new KnowledgeEntry();
        e.setId(id);
        e.setSourceTicketId(1L);
        e.setRepositoryId(REPO_ID);
        e.setErrorFingerprint(fp);
        e.setTitle(title);
        e.setRootCause(rootCause);
        e.setFixSummary("");
        e.setVerificationSummary("");
        e.setStatus("PUBLISHED");
        e.setRedactionApplied(false);
        e.setPublishedBy("taylor");
        e.setPublishedAt(at);
        e.setLockVersion(1);
        return e;
    }
}
