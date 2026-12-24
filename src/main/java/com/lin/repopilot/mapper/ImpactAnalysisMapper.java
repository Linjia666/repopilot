package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.ImpactAnalysis;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface ImpactAnalysisMapper {

    @Insert("INSERT INTO impact_analysis (ticket_id, repository_id, base_snapshot_id, base_index_job_id, "
            + "generated_by, inference_status, static_count, inference_count, confirmed_count) VALUES "
            + "(#{ticketId}, #{repositoryId}, #{baseSnapshotId}, #{baseIndexJobId}, #{generatedBy}, "
            + "#{inferenceStatus}, #{staticCount}, #{inferenceCount}, #{confirmedCount})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ImpactAnalysis analysis);

    @Select("SELECT * FROM impact_analysis WHERE id = #{id}")
    ImpactAnalysis findById(@Param("id") Long id);

    @Select("SELECT * FROM impact_analysis WHERE ticket_id = #{ticketId} ORDER BY id DESC LIMIT 1")
    ImpactAnalysis findLatestByTicketId(@Param("ticketId") Long ticketId);

    @Update("UPDATE impact_analysis SET inference_status = 'PENDING', model_name = #{modelName}, "
            + "inference_error_code = NULL, inference_error_message = NULL, inference_note = NULL, "
            + "inference_generated_at = NULL WHERE id = #{id} "
            + "AND inference_status IN ('NOT_REQUESTED', 'SKIPPED_NO_LLM', 'FAILED')")
    int markInferencePending(@Param("id") Long id, @Param("modelName") String modelName);

    @Update("UPDATE impact_analysis SET inference_status = 'GENERATING' "
            + "WHERE id = #{id} AND inference_status = 'PENDING'")
    int markInferenceGenerating(@Param("id") Long id);

    @Update("UPDATE impact_analysis SET inference_status = 'SKIPPED_NO_LLM', model_name = #{modelName}, "
            + "inference_error_code = NULL, inference_error_message = NULL, inference_note = #{note} "
            + "WHERE id = #{id} AND inference_status IN ('NOT_REQUESTED', 'SKIPPED_NO_LLM', 'FAILED')")
    int markInferenceSkipped(@Param("id") Long id, @Param("modelName") String modelName,
                             @Param("note") String note);

    @Update("UPDATE impact_analysis SET inference_status = 'READY', model_name = #{modelName}, "
            + "inference_error_code = NULL, inference_error_message = NULL, inference_note = #{note}, "
            + "inference_generated_at = #{generatedAt} WHERE id = #{id} AND inference_status = 'GENERATING'")
    int markInferenceReady(@Param("id") Long id, @Param("modelName") String modelName,
                           @Param("note") String note, @Param("generatedAt") LocalDateTime generatedAt);

    @Update("UPDATE impact_analysis SET inference_status = 'FAILED', inference_error_code = #{errorCode}, "
            + "inference_error_message = #{errorMessage}, inference_note = #{note} "
            + "WHERE id = #{id} AND inference_status IN ('PENDING', 'GENERATING')")
    int markInferenceFailed(@Param("id") Long id, @Param("errorCode") String errorCode,
                            @Param("errorMessage") String errorMessage, @Param("note") String note);

    @Update("UPDATE impact_analysis SET "
            + "static_count = (SELECT COUNT(*) FROM impact_item i WHERE i.analysis_id = impact_analysis.id "
            + "AND i.item_status = 'STATIC_FACT'), "
            + "inference_count = (SELECT COUNT(*) FROM impact_item i WHERE i.analysis_id = impact_analysis.id "
            + "AND i.item_status IN ('LLM_INFERENCE', 'HUMAN_CONFIRMED')), "
            + "confirmed_count = (SELECT COUNT(*) FROM impact_item i WHERE i.analysis_id = impact_analysis.id "
            + "AND i.item_status = 'HUMAN_CONFIRMED') WHERE id = #{id}")
    int refreshCounts(@Param("id") Long id);

    @Update("UPDATE impact_analysis SET inference_status = 'FAILED', inference_error_code = 'INFERENCE_FAILED', "
            + "inference_error_message = #{message}, inference_note = #{message} "
            + "WHERE inference_status IN ('PENDING', 'GENERATING')")
    int failStaleInference(@Param("message") String message);
}
