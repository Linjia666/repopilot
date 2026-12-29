package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.PatchRepairRound;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface PatchRepairRoundMapper {

    @Insert("INSERT INTO patch_repair_round (loop_id, ticket_id, investigation_task_id, round_no, status, "
            + "source_patch_suggestion_id, source_patch_version, source_validation_id, feedback_summary, "
            + "feedback_json, llm_call_count) VALUES (#{loopId}, #{ticketId}, #{investigationTaskId}, #{roundNo}, "
            + "#{status}, #{sourcePatchSuggestionId}, #{sourcePatchVersion}, #{sourceValidationId}, "
            + "#{feedbackSummary}, #{feedbackJson}, 0)")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(PatchRepairRound round);

    @Select("SELECT * FROM patch_repair_round WHERE id = #{id}")
    PatchRepairRound findById(@Param("id") Long id);

    @Select("SELECT * FROM patch_repair_round WHERE loop_id = #{loopId} ORDER BY round_no ASC, id ASC")
    List<PatchRepairRound> findByLoopId(@Param("loopId") Long loopId);

    @Update("UPDATE patch_repair_round SET status = 'GENERATING', started_at = #{startedAt} "
            + "WHERE id = #{id} AND status = 'PENDING'")
    int markGenerating(@Param("id") Long id, @Param("startedAt") LocalDateTime startedAt);

    @Update("UPDATE patch_repair_round SET generated_patch_suggestion_id = #{patchId}, "
            + "generated_patch_version = #{patchVersion}, patch_model_name = #{modelName}, "
            + "llm_call_count = #{llmCalls}, status = 'VALIDATING' WHERE id = #{id}")
    int markGenerated(@Param("id") Long id, @Param("patchId") Long patchId,
                      @Param("patchVersion") Integer patchVersion, @Param("modelName") String modelName,
                      @Param("llmCalls") int llmCalls);

    @Update("UPDATE patch_repair_round SET status = #{status}, failure_stage = #{failureStage}, "
            + "generated_patch_suggestion_id = #{generatedPatchId}, generated_patch_version = #{generatedPatchVersion}, "
            + "patch_model_name = #{modelName}, validation_id = #{validationId}, "
            + "validation_status = #{validationStatus}, validation_error_code = #{validationErrorCode}, "
            + "validation_error_message = #{validationErrorMessage}, "
            + "test_quality_summary_id = #{qualitySummaryId}, llm_call_count = #{llmCalls}, "
            + "error_code = #{errorCode}, error_message = #{errorMessage}, finished_at = #{finishedAt} "
            + "WHERE id = #{id}")
    int markFinished(@Param("id") Long id, @Param("status") String status,
                     @Param("failureStage") String failureStage,
                     @Param("generatedPatchId") Long generatedPatchId,
                     @Param("generatedPatchVersion") Integer generatedPatchVersion,
                     @Param("modelName") String modelName,
                     @Param("validationId") Long validationId,
                     @Param("validationStatus") String validationStatus,
                     @Param("validationErrorCode") String validationErrorCode,
                     @Param("validationErrorMessage") String validationErrorMessage,
                     @Param("qualitySummaryId") Long qualitySummaryId,
                     @Param("llmCalls") int llmCalls,
                     @Param("errorCode") String errorCode,
                     @Param("errorMessage") String errorMessage,
                     @Param("finishedAt") LocalDateTime finishedAt);

    @Update("UPDATE patch_repair_round SET status = 'FAILED', failure_stage = 'INFRA', "
            + "error_code = 'REPAIR_INTERRUPTED', error_message = #{message}, finished_at = #{now} "
            + "WHERE status IN ('PENDING', 'GENERATING', 'VALIDATING')")
    int failStale(@Param("message") String message, @Param("now") LocalDateTime now);
}
