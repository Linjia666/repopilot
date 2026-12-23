package com.lin.repopilot.mapper;

import com.lin.repopilot.model.dto.IndexedFileView;
import com.lin.repopilot.model.entity.IndexedFile;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface IndexedFileMapper {

    @Insert("<script>INSERT INTO indexed_file (index_job_id, path, language, size_bytes, line_count, parse_status, parse_error) VALUES "
            + "<foreach collection='list' item='f' separator=','>"
            + "(#{f.indexJobId}, #{f.path}, #{f.language}, #{f.sizeBytes}, #{f.lineCount}, #{f.parseStatus}, #{f.parseError})"
            + "</foreach></script>")
    int batchInsert(@Param("list") List<IndexedFile> list);

    @Select("SELECT * FROM indexed_file WHERE index_job_id = #{jobId} ORDER BY id")
    List<IndexedFile> findByIndexJobId(@Param("jobId") Long jobId);

    @Select("SELECT * FROM indexed_file WHERE index_job_id = #{jobId} AND path = #{path} LIMIT 1")
    IndexedFile findByJobIdAndPath(@Param("jobId") Long jobId, @Param("path") String path);

    @Select("SELECT id AS id, path AS path, language AS language, size_bytes AS sizeBytes, "
            + "line_count AS lineCount, parse_status AS parseStatus, parse_error AS parseError "
            + "FROM indexed_file WHERE index_job_id = #{jobId} AND LOCATE(#{qLower}, LOWER(path)) > 0 "
            + "ORDER BY path LIMIT #{limit}")
    List<IndexedFileView> searchByPath(@Param("jobId") Long jobId, @Param("qLower") String qLower,
                                       @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM indexed_file WHERE index_job_id = #{jobId} "
            + "AND LOCATE(#{qLower}, LOWER(path)) > 0")
    long countByPath(@Param("jobId") Long jobId, @Param("qLower") String qLower);

    @Delete("DELETE FROM indexed_file WHERE index_job_id = #{jobId}")
    int deleteByIndexJobId(@Param("jobId") Long jobId);
}
