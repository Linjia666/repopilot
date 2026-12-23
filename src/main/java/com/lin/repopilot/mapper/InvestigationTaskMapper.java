package com.lin.repopilot.mapper;

import com.lin.repopilot.model.dto.InvestigationSummaryView;
import com.lin.repopilot.model.entity.InvestigationTask;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface InvestigationTaskMapper {

    @Insert("INSERT INTO investigation_task (snapshot_id, index_job_id, question, status, model_name, "
            + "max_steps, max_duration_seconds) VALUES (#{snapshotId}, #{indexJobId}, #{question}, #{status}, "
            + "#{modelName}, #{maxSteps}, #{maxDurationSeconds})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(InvestigationTask task);

    @Select("SELECT * FROM investigation_task WHERE id = #{id}")
    InvestigationTask findById(@Param("id") Long id);

    @Select("<script>SELECT id AS id, snapshot_id AS snapshotId, index_job_id AS indexJobId, question AS question, "
            + "status AS status, model_name AS modelName, step_count AS stepCount, llm_rounds AS llmRounds, "
            + "tool_call_count AS toolCallCount, duplicate_call_count AS duplicateCallCount, "
            + "duration_ms AS durationMs, error_code AS errorCode, error_message AS errorMessage, "
            + "created_at AS createdAt, started_at AS startedAt, finished_at AS finishedAt "
            + "FROM investigation_task "
            + "<where><if test='snapshotId != null'>snapshot_id = #{snapshotId}</if></where> "
            + "ORDER BY id DESC LIMIT #{limit}</script>")
    List<InvestigationSummaryView> findSummaries(@Param("snapshotId") Long snapshotId, @Param("limit") int limit);

    @Update("UPDATE investigation_task SET status = 'INVESTIGATING', started_at = #{startedAt} "
            + "WHERE id = #{id} AND status = 'PENDING'")
    int markInvestigating(@Param("id") Long id, @Param("startedAt") LocalDateTime startedAt);

    @Update("UPDATE investigation_task SET step_count = #{stepCount}, llm_rounds = #{llmRounds}, "
            + "tool_call_count = #{toolCallCount}, duplicate_call_count = #{duplicateCallCount} WHERE id = #{id}")
    int updateCounters(@Param("id") Long id, @Param("stepCount") int stepCount, @Param("llmRounds") int llmRounds,
                       @Param("toolCallCount") int toolCallCount,
                       @Param("duplicateCallCount") int duplicateCallCount);

    @Update("UPDATE investigation_task SET status = 'CONCLUDED', report_json = #{reportJson}, "
            + "duration_ms = #{durationMs}, finished_at = #{finishedAt}, error_code = NULL, error_message = NULL "
            + "WHERE id = #{id} AND status = 'INVESTIGATING'")
    int markConcluded(@Param("id") Long id, @Param("reportJson") String reportJson,
                      @Param("durationMs") long durationMs, @Param("finishedAt") LocalDateTime finishedAt);

    @Update("UPDATE investigation_task SET status = #{status}, error_code = #{errorCode}, "
            + "error_message = #{errorMessage}, duration_ms = #{durationMs}, finished_at = #{finishedAt} "
            + "WHERE id = #{id} AND status IN ('PENDING', 'INVESTIGATING')")
    int markTerminated(@Param("id") Long id, @Param("status") String status,
                       @Param("errorCode") String errorCode, @Param("errorMessage") String errorMessage,
                       @Param("durationMs") Long durationMs, @Param("finishedAt") LocalDateTime finishedAt);

    @Select("SELECT t.* FROM investigation_task t JOIN repository_snapshot s ON s.id = t.snapshot_id "
            + "WHERE s.repository_id = #{repositoryId} AND t.status IN ('PENDING', 'INVESTIGATING') "
            + "ORDER BY t.id DESC LIMIT 1")
    InvestigationTask findActiveByRepositoryId(@Param("repositoryId") Long repositoryId);

    /**
     * Startup recovery: keep the task row and all recorded steps, mark the task FAILED and clear
     * duration because the process died before finishing. Counters keep their recorded values.
     */
    @Update("UPDATE investigation_task SET status = 'FAILED', error_code = 'INVESTIGATION_FAILED', "
            + "error_message = #{message}, duration_ms = NULL, finished_at = #{now} "
            + "WHERE status IN ('PENDING', 'INVESTIGATING')")
    int failStaleTasks(@Param("message") String message, @Param("now") LocalDateTime now);
}
