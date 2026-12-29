package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.PatchRepairLoop;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface PatchRepairLoopMapper {

    @Insert("INSERT INTO patch_repair_loop (ticket_id, investigation_task_id, initial_patch_suggestion_id, "
            + "initial_patch_version, initial_validation_id, status, max_rounds, rounds_used) VALUES "
            + "(#{ticketId}, #{investigationTaskId}, #{initialPatchSuggestionId}, #{initialPatchVersion}, "
            + "#{initialValidationId}, #{status}, #{maxRounds}, 0)")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(PatchRepairLoop loop);

    @Select("SELECT * FROM patch_repair_loop WHERE id = #{id}")
    PatchRepairLoop findById(@Param("id") Long id);

    @Select("SELECT * FROM patch_repair_loop WHERE ticket_id = #{ticketId} AND investigation_task_id = #{taskId} "
            + "AND initial_patch_suggestion_id = #{initialPatchId} LIMIT 1")
    PatchRepairLoop findByInitialPatch(@Param("ticketId") Long ticketId, @Param("taskId") Long taskId,
                                       @Param("initialPatchId") Long initialPatchId);

    @Select("SELECT * FROM patch_repair_loop WHERE ticket_id = #{ticketId} ORDER BY id DESC LIMIT 1")
    PatchRepairLoop findLatestByTicketId(@Param("ticketId") Long ticketId);

    @Select("SELECT * FROM patch_repair_loop WHERE ticket_id = #{ticketId} AND investigation_task_id = #{taskId} "
            + "ORDER BY id DESC LIMIT 1")
    PatchRepairLoop findLatestByTicketAndTask(@Param("ticketId") Long ticketId, @Param("taskId") Long taskId);

    @Update("UPDATE patch_repair_loop SET status = 'RUNNING', started_at = #{startedAt} "
            + "WHERE id = #{id} AND status = 'PENDING'")
    int markRunning(@Param("id") Long id, @Param("startedAt") LocalDateTime startedAt);

    @Update("UPDATE patch_repair_loop SET rounds_used = #{roundsUsed} WHERE id = #{id}")
    int updateRoundsUsed(@Param("id") Long id, @Param("roundsUsed") int roundsUsed);

    @Update("UPDATE patch_repair_loop SET status = #{status}, rounds_used = #{roundsUsed}, "
            + "final_patch_suggestion_id = #{finalPatchId}, final_patch_version = #{finalPatchVersion}, "
            + "final_validation_id = #{finalValidationId}, error_code = #{errorCode}, "
            + "error_message = #{errorMessage}, finished_at = #{finishedAt} "
            + "WHERE id = #{id} AND status IN ('PENDING', 'RUNNING')")
    int finish(@Param("id") Long id, @Param("status") String status, @Param("roundsUsed") int roundsUsed,
               @Param("finalPatchId") Long finalPatchId, @Param("finalPatchVersion") Integer finalPatchVersion,
               @Param("finalValidationId") Long finalValidationId, @Param("errorCode") String errorCode,
               @Param("errorMessage") String errorMessage, @Param("finishedAt") LocalDateTime finishedAt);

    @Update("UPDATE patch_repair_loop SET status = 'FAILED', error_code = 'REPAIR_INTERRUPTED', "
            + "error_message = #{message}, finished_at = #{now} "
            + "WHERE status IN ('PENDING', 'RUNNING')")
    int failStale(@Param("message") String message, @Param("now") LocalDateTime now);
}
