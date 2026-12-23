package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.PatchSuggestion;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface PatchSuggestionMapper {

    @Insert("INSERT INTO patch_suggestion (investigation_task_id, version, status, model_name) "
            + "VALUES (#{investigationTaskId}, #{version}, #{status}, #{modelName})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(PatchSuggestion patch);

    @Select("SELECT * FROM patch_suggestion WHERE id = #{id}")
    PatchSuggestion findById(@Param("id") Long id);

    @Select("SELECT * FROM patch_suggestion WHERE investigation_task_id = #{taskId} "
            + "ORDER BY version DESC LIMIT 1")
    PatchSuggestion findLatestByTaskId(@Param("taskId") Long taskId);

    @Select("SELECT * FROM patch_suggestion WHERE investigation_task_id = #{taskId} AND version = #{version} "
            + "LIMIT 1")
    PatchSuggestion findByTaskIdAndVersion(@Param("taskId") Long taskId, @Param("version") int version);

    @Select("SELECT * FROM patch_suggestion WHERE investigation_task_id = #{taskId} ORDER BY version DESC")
    List<PatchSuggestion> findByTaskId(@Param("taskId") Long taskId);

    @Select("SELECT * FROM patch_suggestion WHERE investigation_task_id = #{taskId} "
            + "AND status IN ('PENDING', 'GENERATING') ORDER BY id DESC LIMIT 1")
    PatchSuggestion findActiveByTaskId(@Param("taskId") Long taskId);

    @Select("SELECT COALESCE(MAX(version), 0) + 1 FROM patch_suggestion WHERE investigation_task_id = #{taskId}")
    int nextVersion(@Param("taskId") Long taskId);

    @Update("UPDATE patch_suggestion SET status = 'GENERATING', started_at = #{startedAt} "
            + "WHERE id = #{id} AND status = 'PENDING'")
    int markGenerating(@Param("id") Long id, @Param("startedAt") LocalDateTime startedAt);

    @Update("UPDATE patch_suggestion SET status = 'READY', diff_text = #{diffText}, edits_json = #{editsJson}, "
            + "validation_json = #{validationJson}, duration_ms = #{durationMs}, finished_at = #{finishedAt}, "
            + "error_code = NULL, error_message = NULL WHERE id = #{id} AND status = 'GENERATING'")
    int markReady(@Param("id") Long id, @Param("diffText") String diffText,
                  @Param("editsJson") String editsJson, @Param("validationJson") String validationJson,
                  @Param("durationMs") Long durationMs, @Param("finishedAt") LocalDateTime finishedAt);

    @Update("UPDATE patch_suggestion SET status = 'FAILED', error_code = #{errorCode}, "
            + "error_message = #{errorMessage}, edits_json = #{editsJson}, validation_json = #{validationJson}, "
            + "diff_text = NULL, duration_ms = #{durationMs}, finished_at = #{finishedAt} "
            + "WHERE id = #{id} AND status IN ('PENDING', 'GENERATING')")
    int markFailed(@Param("id") Long id, @Param("errorCode") String errorCode,
                   @Param("errorMessage") String errorMessage, @Param("editsJson") String editsJson,
                   @Param("validationJson") String validationJson, @Param("durationMs") Long durationMs,
                   @Param("finishedAt") LocalDateTime finishedAt);

    /**
     * Startup recovery: rows left PENDING/GENERATING by a previous process can never finish.
     * Pre-existing JSON/diff columns stay null; no fake diff is produced.
     */
    @Update("UPDATE patch_suggestion SET status = 'FAILED', error_code = 'PATCH_FAILED', "
            + "error_message = #{message}, duration_ms = NULL, finished_at = #{now} "
            + "WHERE status IN ('PENDING', 'GENERATING')")
    int failStale(@Param("message") String message, @Param("now") LocalDateTime now);
}
