package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.SecretScan;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface SecretScanMapper {

    @Insert("INSERT INTO secret_scan (index_job_id, files_scanned, files_skipped_sensitive, "
            + "finding_count, truncated) VALUES (#{indexJobId}, #{filesScanned}, #{filesSkippedSensitive}, "
            + "#{findingCount}, #{truncated})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(SecretScan scan);

    @Select("SELECT * FROM secret_scan WHERE index_job_id = #{jobId}")
    SecretScan findByIndexJobId(@Param("jobId") Long jobId);
}
