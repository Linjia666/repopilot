package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.IndexJob;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface IndexJobMapper {

    @Insert("INSERT INTO index_job (snapshot_id, status) VALUES (#{snapshotId}, #{status})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(IndexJob job);

    @Select("SELECT * FROM index_job WHERE id = #{id}")
    IndexJob findById(@Param("id") Long id);

    @Select("SELECT * FROM index_job WHERE snapshot_id = #{snapshotId} ORDER BY id DESC LIMIT 1")
    IndexJob findLatestBySnapshotId(@Param("snapshotId") Long snapshotId);

    @Select("SELECT * FROM index_job WHERE snapshot_id = #{snapshotId} AND status = 'SUCCESS' ORDER BY id DESC LIMIT 1")
    IndexJob findLatestSuccessBySnapshotId(@Param("snapshotId") Long snapshotId);

    @Select("SELECT * FROM index_job WHERE snapshot_id = #{snapshotId} AND status IN ('PENDING', 'INDEXING') "
            + "ORDER BY id DESC LIMIT 1")
    IndexJob findActiveBySnapshotId(@Param("snapshotId") Long snapshotId);

    @Select("SELECT j.* FROM index_job j JOIN repository_snapshot s ON s.id = j.snapshot_id "
            + "WHERE s.repository_id = #{repositoryId} AND j.status IN ('PENDING', 'INDEXING') "
            + "ORDER BY j.id DESC LIMIT 1")
    IndexJob findActiveByRepositoryId(@Param("repositoryId") Long repositoryId);

    @Update("UPDATE index_job SET status = 'INDEXING', started_at = #{startedAt}, total_files = #{totalFiles}, "
            + "processed_files = 0 WHERE id = #{id} AND status = 'PENDING'")
    int markIndexing(@Param("id") Long id, @Param("startedAt") LocalDateTime startedAt,
                     @Param("totalFiles") int totalFiles);

    @Update("UPDATE index_job SET processed_files = #{processedFiles} WHERE id = #{id} AND status = 'INDEXING'")
    int updateProgress(@Param("id") Long id, @Param("processedFiles") int processedFiles);

    @Update("UPDATE index_job SET status = 'SUCCESS', processed_files = total_files, parsed = #{parsed}, "
            + "parse_failed = #{parseFailed}, skipped = #{skipped}, skipped_sensitive = #{skippedSensitive}, "
            + "symbol_count = #{symbolCount}, call_edge_count = #{callEdgeCount}, resolved = #{resolved}, "
            + "unresolved = #{unresolved}, duration_ms = #{durationMs}, error_code = NULL, error_message = NULL, "
            + "started_at = COALESCE(started_at, #{finishedAt}), finished_at = #{finishedAt} "
            + "WHERE id = #{id} AND status = 'INDEXING'")
    int markSuccess(@Param("id") Long id, @Param("parsed") int parsed, @Param("parseFailed") int parseFailed,
                    @Param("skipped") int skipped, @Param("skippedSensitive") int skippedSensitive,
                    @Param("symbolCount") int symbolCount, @Param("callEdgeCount") int callEdgeCount,
                    @Param("resolved") int resolved, @Param("unresolved") int unresolved,
                    @Param("durationMs") long durationMs, @Param("finishedAt") LocalDateTime finishedAt);

    @Update("UPDATE index_job SET status = 'FAILED', error_code = #{errorCode}, error_message = #{errorMessage}, "
            + "total_files = 0, processed_files = 0, parsed = 0, parse_failed = 0, skipped = 0, "
            + "skipped_sensitive = 0, symbol_count = 0, call_edge_count = 0, resolved = 0, unresolved = 0, "
            + "duration_ms = #{durationMs}, finished_at = #{finishedAt} "
            + "WHERE id = #{id} AND status IN ('PENDING', 'INDEXING')")
    int markFailed(@Param("id") Long id, @Param("errorCode") String errorCode,
                   @Param("errorMessage") String errorMessage, @Param("durationMs") Long durationMs,
                   @Param("finishedAt") LocalDateTime finishedAt);

    /**
     * Startup recovery: keep the job row as FAILED, zero every progress/statistics column,
     * and clear duration because the process died before finishing.
     */
    @Update("UPDATE index_job SET status = 'FAILED', error_code = 'INDEX_FAILED', error_message = #{message}, "
            + "total_files = 0, processed_files = 0, parsed = 0, parse_failed = 0, skipped = 0, "
            + "skipped_sensitive = 0, symbol_count = 0, call_edge_count = 0, resolved = 0, unresolved = 0, "
            + "duration_ms = NULL, finished_at = #{now} WHERE status IN ('PENDING', 'INDEXING')")
    int failStaleJobs(@Param("message") String message, @Param("now") LocalDateTime now);

    @Select("SELECT id FROM index_job WHERE status IN ('PENDING', 'INDEXING') ORDER BY id")
    List<Long> findStaleIds();

    @Delete("DELETE FROM index_job WHERE snapshot_id = #{snapshotId} AND status = 'SUCCESS' AND id <> #{keepId}")
    int deleteOtherSuccess(@Param("snapshotId") Long snapshotId, @Param("keepId") Long keepId);
}
