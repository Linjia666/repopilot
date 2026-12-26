package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.KnowledgeEntry;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * Knowledge entry persistence. Search queries always enforce status = 'PUBLISHED' in SQL for
 * published search/similarity; the management list is the only place DRAFT rows can be listed.
 */
public interface KnowledgeEntryMapper {

    @Insert("INSERT INTO knowledge_entry (source_ticket_id, source_task_id, repository_id, error_fingerprint, "
            + "title, root_cause, fix_summary, verification_summary, status, redaction_applied, edited_by, "
            + "published_by, published_at, lock_version) VALUES (#{sourceTicketId}, #{sourceTaskId}, "
            + "#{repositoryId}, #{errorFingerprint}, #{title}, #{rootCause}, #{fixSummary}, "
            + "#{verificationSummary}, #{status}, #{redactionApplied}, #{editedBy}, #{publishedBy}, "
            + "#{publishedAt}, #{lockVersion})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(KnowledgeEntry entry);

    @Select("SELECT * FROM knowledge_entry WHERE id = #{id}")
    KnowledgeEntry findById(@Param("id") Long id);

    @Select("SELECT * FROM knowledge_entry WHERE source_ticket_id = #{sourceTicketId}")
    KnowledgeEntry findBySourceTicketId(@Param("sourceTicketId") Long sourceTicketId);

    @Update("UPDATE knowledge_entry SET title = #{e.title}, root_cause = #{e.rootCause}, "
            + "fix_summary = #{e.fixSummary}, verification_summary = #{e.verificationSummary}, "
            + "redaction_applied = #{e.redactionApplied}, edited_by = #{e.editedBy}, "
            + "lock_version = lock_version + 1, updated_at = #{e.updatedAt} "
            + "WHERE id = #{e.id} AND status = 'DRAFT' AND lock_version = #{expectedLockVersion}")
    int updateDraft(@Param("e") KnowledgeEntry entry, @Param("expectedLockVersion") int expectedLockVersion);

    @Update("UPDATE knowledge_entry SET status = 'PUBLISHED', title = #{e.title}, "
            + "root_cause = #{e.rootCause}, fix_summary = #{e.fixSummary}, "
            + "verification_summary = #{e.verificationSummary}, redaction_applied = #{e.redactionApplied}, "
            + "published_by = #{e.publishedBy}, published_at = #{e.publishedAt}, "
            + "lock_version = lock_version + 1, updated_at = #{e.updatedAt} "
            + "WHERE id = #{e.id} AND status = 'DRAFT' AND lock_version = #{expectedLockVersion}")
    int publish(@Param("e") KnowledgeEntry entry, @Param("expectedLockVersion") int expectedLockVersion);

    @Select("<script>SELECT * FROM knowledge_entry WHERE 1 = 1 "
            + "<if test='status != null'>AND status = #{status} </if>"
            + "<if test='repositoryId != null'>AND repository_id = #{repositoryId} </if>"
            + "<if test='keyword != null'>AND (LOCATE(#{keyword}, title) &gt; 0 "
            + "OR LOCATE(#{keyword}, root_cause) &gt; 0 OR LOCATE(#{keyword}, fix_summary) &gt; 0 "
            + "OR LOCATE(#{keyword}, verification_summary) &gt; 0) </if>"
            + "ORDER BY updated_at DESC, id DESC LIMIT #{offset}, #{size}</script>")
    List<KnowledgeEntry> findPage(@Param("status") String status, @Param("repositoryId") Long repositoryId,
                                  @Param("keyword") String keyword, @Param("offset") long offset,
                                  @Param("size") int size);

    @Select("<script>SELECT COUNT(*) FROM knowledge_entry WHERE 1 = 1 "
            + "<if test='status != null'>AND status = #{status} </if>"
            + "<if test='repositoryId != null'>AND repository_id = #{repositoryId} </if>"
            + "<if test='keyword != null'>AND (LOCATE(#{keyword}, title) &gt; 0 "
            + "OR LOCATE(#{keyword}, root_cause) &gt; 0 OR LOCATE(#{keyword}, fix_summary) &gt; 0 "
            + "OR LOCATE(#{keyword}, verification_summary) &gt; 0) </if>"
            + "</script>")
    long countPage(@Param("status") String status, @Param("repositoryId") Long repositoryId,
                   @Param("keyword") String keyword);

    /**
     * Bounded candidate recall for published search / ticket similarity. SQL enforces
     * status = 'PUBLISHED' and the optional repository / self exclusion; exact fingerprint equality
     * or at least one keyword LOCATE hit is required. Exact scoring and ordering happen in Java.
     */
    @Select("<script>SELECT * FROM knowledge_entry WHERE status = 'PUBLISHED' "
            + "<if test='repositoryId != null'>AND repository_id = #{repositoryId} </if>"
            + "<if test='excludeTicketId != null'>AND source_ticket_id &lt;&gt; #{excludeTicketId} </if>"
            + "<choose>"
            + "<when test='keywords != null and keywords.size() &gt; 0'>"
            + "AND ("
            + "<if test='fingerprint != null'>error_fingerprint = #{fingerprint} OR </if>"
            + "<foreach collection='keywords' item='kw' separator=' OR '>"
            + "LOCATE(#{kw}, title) &gt; 0 OR LOCATE(#{kw}, root_cause) &gt; 0 "
            + "OR LOCATE(#{kw}, fix_summary) &gt; 0 OR LOCATE(#{kw}, verification_summary) &gt; 0"
            + "</foreach>"
            + ") "
            + "</when>"
            + "<otherwise>"
            + "<if test='fingerprint != null'>AND error_fingerprint = #{fingerprint} </if>"
            + "<if test='fingerprint == null'>AND 1 = 0 </if>"
            + "</otherwise>"
            + "</choose>"
            + "<if test='fingerprint != null'>ORDER BY (error_fingerprint = #{fingerprint}) DESC, "
            + "published_at DESC, id DESC LIMIT #{limit}</if>"
            + "<if test='fingerprint == null'>ORDER BY published_at DESC, id DESC LIMIT #{limit}</if>"
            + "</script>")
    List<KnowledgeEntry> searchPublishedCandidates(@Param("repositoryId") Long repositoryId,
                                                   @Param("excludeTicketId") Long excludeTicketId,
                                                   @Param("fingerprint") String fingerprint,
                                                   @Param("keywords") List<String> keywords,
                                                   @Param("limit") int limit);
}
