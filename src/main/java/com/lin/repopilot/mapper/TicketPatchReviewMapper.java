package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.TicketPatchReview;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * Append-only patch review history. Only INSERT and SELECT are exposed on purpose: a review row
 * is immutable once written, and old rows are kept even after the referenced patch/validation
 * changes (therefore there is no foreign key to patch_suggestion / patch_validation).
 */
public interface TicketPatchReviewMapper {

    @Insert("INSERT INTO ticket_patch_review (ticket_id, investigation_task_id, patch_suggestion_id, "
            + "patch_version, patch_validation_id, diff_hash, decision, reviewer, reason, created_at) "
            + "VALUES (#{ticketId}, #{investigationTaskId}, #{patchSuggestionId}, #{patchVersion}, "
            + "#{patchValidationId}, #{diffHash}, #{decision}, #{reviewer}, #{reason}, #{createdAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(TicketPatchReview review);

    @Select("SELECT * FROM ticket_patch_review WHERE id = #{id}")
    TicketPatchReview findById(@Param("id") Long id);

    @Select("SELECT * FROM ticket_patch_review WHERE ticket_id = #{ticketId} ORDER BY id DESC LIMIT 1")
    TicketPatchReview findLatestByTicketId(@Param("ticketId") Long ticketId);

    @Select("SELECT * FROM ticket_patch_review WHERE ticket_id = #{ticketId} ORDER BY id DESC")
    List<TicketPatchReview> findByTicketId(@Param("ticketId") Long ticketId);
}
