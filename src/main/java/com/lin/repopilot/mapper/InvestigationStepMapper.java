package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.InvestigationStep;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface InvestigationStepMapper {

    @Insert("INSERT INTO investigation_step (task_id, seq, step_type, tool_name, tool_args, result_summary, "
            + "result_status, evidence_refs, duration_ms) VALUES (#{taskId}, #{seq}, #{stepType}, #{toolName}, "
            + "#{toolArgs}, #{resultSummary}, #{resultStatus}, #{evidenceRefs}, #{durationMs})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(InvestigationStep step);

    @Select("SELECT COALESCE(MAX(seq), 0) FROM investigation_step WHERE task_id = #{taskId}")
    int findMaxSeq(@Param("taskId") Long taskId);

    @Select("SELECT * FROM investigation_step WHERE task_id = #{taskId} AND seq > #{afterSeq} ORDER BY seq")
    List<InvestigationStep> findByTaskIdAfter(@Param("taskId") Long taskId, @Param("afterSeq") int afterSeq);
}
