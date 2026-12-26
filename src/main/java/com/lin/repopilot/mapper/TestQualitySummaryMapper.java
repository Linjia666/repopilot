package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.TestQualitySummary;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface TestQualitySummaryMapper {

    String COLUMNS = "patch_validation_id, report_status, reason_code, reason, parse_note, test_verdict, "
            + "validation_status, total_count, passed_count, failed_count, error_count, skipped_count, "
            + "case_duration_ms, report_file_count, cases_truncated, coverage_status, line_coverage_pct, "
            + "branch_coverage_pct, baseline_validation_id, baseline_report_status, compare_status, compare_note, "
            + "new_failure_count, fixed_failure_count, unchanged_failure_count, created_at, updated_at";

    String VALUES = "#{patchValidationId}, #{reportStatus}, #{reasonCode}, #{reason}, #{parseNote}, #{testVerdict}, "
            + "#{validationStatus}, #{totalCount}, #{passedCount}, #{failedCount}, #{errorCount}, #{skippedCount}, "
            + "#{caseDurationMs}, #{reportFileCount}, #{casesTruncated}, #{coverageStatus}, #{lineCoveragePct}, "
            + "#{branchCoveragePct}, #{baselineValidationId}, #{baselineReportStatus}, #{compareStatus}, #{compareNote}, "
            + "#{newFailureCount}, #{fixedFailureCount}, #{unchangedFailureCount}, #{createdAt}, #{updatedAt}";

    String ASSIGNMENTS = "report_status=#{reportStatus}, reason_code=#{reasonCode}, reason=#{reason}, "
            + "parse_note=#{parseNote}, test_verdict=#{testVerdict}, validation_status=#{validationStatus}, "
            + "total_count=#{totalCount}, passed_count=#{passedCount}, failed_count=#{failedCount}, "
            + "error_count=#{errorCount}, skipped_count=#{skippedCount}, case_duration_ms=#{caseDurationMs}, "
            + "report_file_count=#{reportFileCount}, cases_truncated=#{casesTruncated}, "
            + "coverage_status=#{coverageStatus}, line_coverage_pct=#{lineCoveragePct}, "
            + "branch_coverage_pct=#{branchCoveragePct}, baseline_validation_id=#{baselineValidationId}, "
            + "baseline_report_status=#{baselineReportStatus}, compare_status=#{compareStatus}, "
            + "compare_note=#{compareNote}, new_failure_count=#{newFailureCount}, "
            + "fixed_failure_count=#{fixedFailureCount}, unchanged_failure_count=#{unchangedFailureCount}, "
            + "updated_at=#{updatedAt}";

    @Insert("INSERT INTO test_quality_summary (" + COLUMNS + ") VALUES (" + VALUES + ")")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(TestQualitySummary summary);

    @Update("UPDATE test_quality_summary SET " + ASSIGNMENTS + " WHERE id = #{id}")
    int update(TestQualitySummary summary);

    @Select("SELECT * FROM test_quality_summary WHERE patch_validation_id = #{patchValidationId}")
    TestQualitySummary findByValidationId(@Param("patchValidationId") Long patchValidationId);
}
