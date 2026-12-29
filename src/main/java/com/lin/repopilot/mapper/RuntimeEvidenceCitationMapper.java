package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.RuntimeEvidenceCitation;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface RuntimeEvidenceCitationMapper {

    @Insert("INSERT INTO runtime_evidence_citation (task_id, citation_type, source_id, trace_id, "
            + "record_key, note, queried_at, verified_at, status, reject_reason) VALUES "
            + "(#{taskId}, #{citationType}, #{sourceId}, #{traceId}, #{recordKey}, #{note}, "
            + "#{queriedAt}, #{verifiedAt}, #{status}, #{rejectReason})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(RuntimeEvidenceCitation citation);

    @Select("SELECT * FROM runtime_evidence_citation WHERE task_id = #{taskId} ORDER BY id ASC")
    List<RuntimeEvidenceCitation> findByTaskId(@Param("taskId") Long taskId);
}
