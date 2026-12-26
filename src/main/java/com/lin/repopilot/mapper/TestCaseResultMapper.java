package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.TestCaseResult;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface TestCaseResultMapper {

    @Insert("<script>INSERT INTO test_case_result (summary_id, patch_validation_id, suite_name, classname, "
            + "test_name, case_key_hash, status, duration_ms, failure_message, failure_detail, compare_tag, created_at) "
            + "VALUES <foreach collection='list' item='c' separator=','>"
            + "(#{c.summaryId}, #{c.patchValidationId}, #{c.suiteName}, #{c.classname}, #{c.testName}, "
            + "#{c.caseKeyHash}, #{c.status}, #{c.durationMs}, #{c.failureMessage}, #{c.failureDetail}, "
            + "#{c.compareTag}, #{c.createdAt})</foreach></script>")
    int insertBatch(@Param("list") List<TestCaseResult> list);

    @Delete("DELETE FROM test_case_result WHERE summary_id = #{summaryId}")
    int deleteBySummaryId(@Param("summaryId") Long summaryId);

    @Select("SELECT * FROM test_case_result WHERE summary_id = #{summaryId} ORDER BY id ASC")
    List<TestCaseResult> findBySummaryId(@Param("summaryId") Long summaryId);
}
