package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.RuntimeLogEntry;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface RuntimeLogMapper {

    @Insert("INSERT IGNORE INTO runtime_log_entry (log_id, service_name, trace_id, level, event_name, "
            + "message, occurred_at, source, payload_hash, redaction_applied, retention_until) VALUES "
            + "(#{logId}, #{serviceName}, #{traceId}, #{level}, #{eventName}, #{message}, #{occurredAt}, "
            + "#{source}, #{payloadHash}, #{redactionApplied}, #{retentionUntil})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertIgnore(RuntimeLogEntry entry);

    @Select("SELECT * FROM runtime_log_entry WHERE log_id = #{logId}")
    RuntimeLogEntry findByLogId(@Param("logId") String logId);

    @Select("<script>SELECT * FROM runtime_log_entry WHERE 1=1 "
            + "<if test='traceId != null'>AND trace_id = #{traceId} </if>"
            + "<if test='serviceName != null'>AND service_name = #{serviceName} </if>"
            + "<if test='level != null'>AND level = #{level} </if>"
            + "<if test='from != null'>AND occurred_at &gt;= #{from} </if>"
            + "<if test='to != null'>AND occurred_at &lt;= #{to} </if>"
            + "ORDER BY occurred_at ASC, id ASC LIMIT #{limit}</script>")
    List<RuntimeLogEntry> query(@Param("traceId") String traceId,
                                @Param("serviceName") String serviceName,
                                @Param("level") String level,
                                @Param("from") LocalDateTime from,
                                @Param("to") LocalDateTime to,
                                @Param("limit") int limit);

    @Delete("<script>DELETE FROM runtime_log_entry WHERE retention_until &lt; #{now} LIMIT #{limit}</script>")
    int deleteExpired(@Param("now") LocalDateTime now, @Param("limit") int limit);
}
