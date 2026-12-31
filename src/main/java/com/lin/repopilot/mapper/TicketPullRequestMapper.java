package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.TicketPullRequest;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * Pull request records. One PR row per ticket (unique ticket_id); the row is inserted only after
 * the remote branch and the GitHub PR have both been created, so failures never leave a
 * half-created record behind.
 */
public interface TicketPullRequestMapper {

    @Insert("INSERT INTO ticket_pull_request (ticket_id, delivery_id, review_id, patch_suggestion_id, "
            + "patch_version, patch_validation_id, diff_hash, repository_id, base_branch, base_commit_sha, "
            + "branch_name, commit_sha, pr_number, pr_url, pr_state, ci_status, ci_summary, ci_checked_at, "
            + "created_by, created_at, updated_at) VALUES (#{ticketId}, #{deliveryId}, #{reviewId}, "
            + "#{patchSuggestionId}, #{patchVersion}, #{patchValidationId}, #{diffHash}, #{repositoryId}, "
            + "#{baseBranch}, #{baseCommitSha}, #{branchName}, #{commitSha}, #{prNumber}, #{prUrl}, #{prState}, "
            + "#{ciStatus}, #{ciSummary}, #{ciCheckedAt}, #{createdBy}, #{createdAt}, #{updatedAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(TicketPullRequest pullRequest);

    @Select("SELECT * FROM ticket_pull_request WHERE id = #{id}")
    TicketPullRequest findById(@Param("id") Long id);

    @Select("SELECT * FROM ticket_pull_request WHERE ticket_id = #{ticketId} ORDER BY id DESC LIMIT 1")
    TicketPullRequest findByTicketId(@Param("ticketId") Long ticketId);

    @Update("UPDATE ticket_pull_request SET pr_state = #{prState}, ci_status = #{ciStatus}, "
            + "ci_summary = #{ciSummary}, ci_checked_at = #{ciCheckedAt} WHERE id = #{id}")
    int updateStatus(@Param("id") Long id, @Param("prState") String prState, @Param("ciStatus") String ciStatus,
                     @Param("ciSummary") String ciSummary, @Param("ciCheckedAt") LocalDateTime ciCheckedAt);
}
