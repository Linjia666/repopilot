package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.BugTicket;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface BugTicketMapper {

    @Insert("INSERT INTO bug_ticket (ticket_no, title, description, priority, bug_type, status, repository_id, "
            + "snapshot_id, commit_sha, branch, environment, trace_id, error_fingerprint, stack_log, reporter, "
            + "assignee, lock_version) VALUES (#{ticketNo}, #{title}, #{description}, #{priority}, #{bugType}, "
            + "#{status}, #{repositoryId}, #{snapshotId}, #{commitSha}, #{branch}, #{environment}, #{traceId}, "
            + "#{errorFingerprint}, #{stackLog}, #{reporter}, #{assignee}, 0)")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(BugTicket ticket);

    @Select("SELECT * FROM bug_ticket WHERE id = #{id}")
    BugTicket findById(@Param("id") Long id);

    @Select("SELECT MAX(ticket_no) FROM bug_ticket WHERE ticket_no LIKE CONCAT(#{prefix}, '%')")
    String findMaxTicketNoByPrefix(@Param("prefix") String prefix);

    @Update("UPDATE bug_ticket SET title = #{t.title}, description = #{t.description}, priority = #{t.priority}, "
            + "bug_type = #{t.bugType}, repository_id = #{t.repositoryId}, snapshot_id = #{t.snapshotId}, "
            + "commit_sha = #{t.commitSha}, branch = #{t.branch}, environment = #{t.environment}, "
            + "trace_id = #{t.traceId}, error_fingerprint = #{t.errorFingerprint}, stack_log = #{t.stackLog}, "
            + "assignee = #{t.assignee}, lock_version = lock_version + 1 "
            + "WHERE id = #{t.id} AND status = 'OPEN' AND deleted_at IS NULL AND lock_version = #{expectedLockVersion}")
    int updateOpen(@Param("t") BugTicket ticket, @Param("expectedLockVersion") int expectedLockVersion);

    @Update("UPDATE bug_ticket SET status = #{toStatus}, lock_version = lock_version + 1, "
            + "rejected_reason = CASE WHEN #{rejectedReason} IS NULL THEN rejected_reason ELSE #{rejectedReason} END "
            + "WHERE id = #{id} AND status = #{fromStatus} AND lock_version = #{expectedLockVersion} "
            + "AND deleted_at IS NULL")
    int transitionStatus(@Param("id") Long id, @Param("fromStatus") String fromStatus,
                         @Param("toStatus") String toStatus,
                         @Param("expectedLockVersion") int expectedLockVersion,
                         @Param("rejectedReason") String rejectedReason);

    @Update("UPDATE bug_ticket SET deleted_at = #{now}, lock_version = lock_version + 1 "
            + "WHERE id = #{id} AND status = 'OPEN' AND deleted_at IS NULL AND lock_version = #{expectedLockVersion}")
    int softDelete(@Param("id") Long id, @Param("expectedLockVersion") int expectedLockVersion,
                   @Param("now") LocalDateTime now);

    @Select("<script>SELECT * FROM bug_ticket WHERE deleted_at IS NULL "
            + "<if test='status != null'>AND status = #{status} </if>"
            + "<if test='priority != null'>AND priority = #{priority} </if>"
            + "<if test='bugType != null'>AND bug_type = #{bugType} </if>"
            + "<if test='repositoryId != null'>AND repository_id = #{repositoryId} </if>"
            + "<if test='keyword != null'>AND (LOCATE(#{keyword}, ticket_no) &gt; 0 "
            + "OR LOCATE(#{keyword}, title) &gt; 0 OR LOCATE(#{keyword}, trace_id) &gt; 0) </if>"
            + "ORDER BY id DESC LIMIT #{offset}, #{size}</script>")
    List<BugTicket> findPage(@Param("status") String status, @Param("priority") String priority,
                             @Param("bugType") String bugType, @Param("repositoryId") Long repositoryId,
                             @Param("keyword") String keyword, @Param("offset") long offset,
                             @Param("size") int size);

    @Select("<script>SELECT COUNT(*) FROM bug_ticket WHERE deleted_at IS NULL "
            + "<if test='status != null'>AND status = #{status} </if>"
            + "<if test='priority != null'>AND priority = #{priority} </if>"
            + "<if test='bugType != null'>AND bug_type = #{bugType} </if>"
            + "<if test='repositoryId != null'>AND repository_id = #{repositoryId} </if>"
            + "<if test='keyword != null'>AND (LOCATE(#{keyword}, ticket_no) &gt; 0 "
            + "OR LOCATE(#{keyword}, title) &gt; 0 OR LOCATE(#{keyword}, trace_id) &gt; 0) </if>"
            + "</script>")
    long countPage(@Param("status") String status, @Param("priority") String priority,
                   @Param("bugType") String bugType, @Param("repositoryId") Long repositoryId,
                   @Param("keyword") String keyword);

    @Select("SELECT COUNT(*) FROM bug_ticket WHERE repository_id = #{repositoryId}")
    int countByRepositoryId(@Param("repositoryId") Long repositoryId);

    @Select("SELECT COUNT(*) FROM bug_ticket WHERE repository_id = #{repositoryId} AND deleted_at IS NULL")
    int countByRepositoryIdAndNotDeleted(@Param("repositoryId") Long repositoryId);

    @Select("SELECT * FROM bug_ticket WHERE status = #{status} AND deleted_at IS NULL AND id > #{afterId} "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<BugTicket> findByStatusNotDeletedAfter(@Param("status") String status, @Param("afterId") long afterId,
                                               @Param("limit") int limit);
}
