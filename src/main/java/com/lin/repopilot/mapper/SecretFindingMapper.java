package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.SecretFinding;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface SecretFindingMapper {

    @Insert("<script>INSERT INTO secret_finding (index_job_id, path, line_no, finding_type, masked_snippet) VALUES "
            + "<foreach collection='list' item='f' separator=','>"
            + "(#{f.indexJobId}, #{f.path}, #{f.lineNo}, #{f.findingType}, #{f.maskedSnippet})"
            + "</foreach></script>")
    int batchInsert(@Param("list") List<SecretFinding> list);

    @Select("SELECT * FROM secret_finding WHERE index_job_id = #{jobId} ORDER BY path, line_no, id")
    List<SecretFinding> findByIndexJobId(@Param("jobId") Long jobId);
}
