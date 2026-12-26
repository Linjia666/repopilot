package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.PatchValidation;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface PatchValidationMapper {

    @Insert("INSERT INTO patch_validation (patch_suggestion_id, status, image) "
            + "VALUES (#{patchSuggestionId}, #{status}, #{image})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(PatchValidation validation);

    @Select("SELECT * FROM patch_validation WHERE id = #{id}")
    PatchValidation findById(@Param("id") Long id);

    @Select("SELECT * FROM patch_validation WHERE patch_suggestion_id = #{patchId} ORDER BY id DESC LIMIT 1")
    PatchValidation findLatestByPatchId(@Param("patchId") Long patchId);

    @Select("SELECT * FROM patch_validation WHERE patch_suggestion_id = #{patchId} "
            + "AND status NOT IN ('PENDING', 'RUNNING') ORDER BY id DESC LIMIT 1")
    PatchValidation findLatestTerminalByPatchId(@Param("patchId") Long patchId);

    @Select("SELECT * FROM patch_validation WHERE patch_suggestion_id = #{patchId} "
            + "AND status IN ('PENDING', 'RUNNING') ORDER BY id DESC LIMIT 1")
    PatchValidation findActiveByPatchId(@Param("patchId") Long patchId);

    @Update("UPDATE patch_validation SET status = 'RUNNING', started_at = #{startedAt} "
            + "WHERE id = #{id} AND status = 'PENDING'")
    int markRunning(@Param("id") Long id, @Param("startedAt") LocalDateTime startedAt);

    @Update("UPDATE patch_validation SET status = #{status}, error_code = #{errorCode}, "
            + "error_message = #{errorMessage}, log_text = #{logText}, exit_code = #{exitCode}, "
            + "duration_ms = #{durationMs}, finished_at = #{finishedAt} "
            + "WHERE id = #{id} AND status IN ('PENDING', 'RUNNING')")
    int markFinished(@Param("id") Long id, @Param("status") String status,
                     @Param("errorCode") String errorCode, @Param("errorMessage") String errorMessage,
                     @Param("logText") String logText, @Param("exitCode") Integer exitCode,
                     @Param("durationMs") Long durationMs, @Param("finishedAt") LocalDateTime finishedAt);

    /**
     * Startup recovery: validations left PENDING/RUNNING by a previous process can never finish.
     * Logs stay as persisted so far; no fake result is produced.
     */
    @Update("UPDATE patch_validation SET status = 'FAILED', error_code = 'SANDBOX_INTERRUPTED', "
            + "error_message = #{message}, duration_ms = NULL, finished_at = #{now} "
            + "WHERE status IN ('PENDING', 'RUNNING')")
    int failStale(@Param("message") String message, @Param("now") LocalDateTime now);
}
