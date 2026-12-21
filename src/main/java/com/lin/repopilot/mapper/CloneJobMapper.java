package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.CloneJob;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface CloneJobMapper {

    @Insert("INSERT INTO clone_job (repository_id, status) VALUES (#{repositoryId}, #{status})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(CloneJob job);

    @Select("SELECT * FROM clone_job WHERE id = #{id}")
    CloneJob findById(@Param("id") Long id);

    @Select("SELECT * FROM clone_job WHERE repository_id = #{repositoryId} AND status IN ('PENDING', 'CLONING') "
            + "ORDER BY id DESC LIMIT 1")
    CloneJob findActiveByRepositoryId(@Param("repositoryId") Long repositoryId);

    @Select("SELECT * FROM clone_job WHERE repository_id = #{repositoryId} ORDER BY id DESC LIMIT 1")
    CloneJob findLatestByRepositoryId(@Param("repositoryId") Long repositoryId);

    @Update("UPDATE clone_job SET status = 'CLONING', started_at = #{startedAt} WHERE id = #{id} AND status = 'PENDING'")
    int markCloning(@Param("id") Long id, @Param("startedAt") LocalDateTime startedAt);

    @Update("UPDATE clone_job SET status = 'SUCCESS', snapshot_id = #{snapshotId}, error_code = NULL, "
            + "error_message = NULL, started_at = COALESCE(started_at, #{finishedAt}), finished_at = #{finishedAt} "
            + "WHERE id = #{id}")
    int markSuccess(@Param("id") Long id, @Param("snapshotId") Long snapshotId, @Param("finishedAt") LocalDateTime finishedAt);

    @Update("UPDATE clone_job SET status = 'FAILED', error_code = 'CLONE_FAILED', error_message = #{message}, "
            + "finished_at = #{now} WHERE status IN ('PENDING', 'CLONING')")
    int failStaleJobs(@Param("message") String message, @Param("now") LocalDateTime now);

    @Update("UPDATE clone_job SET status = 'FAILED', error_code = #{errorCode}, error_message = #{errorMessage}, "
            + "finished_at = #{finishedAt} WHERE id = #{id}")
    int markFailed(@Param("id") Long id, @Param("errorCode") String errorCode,
                   @Param("errorMessage") String errorMessage, @Param("finishedAt") LocalDateTime finishedAt);
}
