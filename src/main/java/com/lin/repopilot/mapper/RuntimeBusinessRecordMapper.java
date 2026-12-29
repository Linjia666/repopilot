package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.RuntimeBusinessRecord;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface RuntimeBusinessRecordMapper {

    @Insert("INSERT IGNORE INTO runtime_business_record (service_name, record_type, record_key, trace_id, "
            + "occurred_at, data_json, redaction_applied, payload_hash, retention_until) VALUES "
            + "(#{serviceName}, #{recordType}, #{recordKey}, #{traceId}, #{occurredAt}, #{dataJson}, "
            + "#{redactionApplied}, #{payloadHash}, #{retentionUntil})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertIgnore(RuntimeBusinessRecord record);

    @Select("SELECT * FROM runtime_business_record WHERE id = #{id}")
    RuntimeBusinessRecord findById(@Param("id") Long id);

    @Select("<script>SELECT * FROM runtime_business_record WHERE 1=1 "
            + "<if test='serviceName != null'>AND service_name = #{serviceName} </if>"
            + "<if test='recordType != null'>AND record_type = #{recordType} </if>"
            + "<if test='recordKey != null'>AND record_key = #{recordKey} </if>"
            + "<if test='traceId != null'>AND trace_id = #{traceId} </if>"
            + "ORDER BY captured_at DESC, id DESC LIMIT #{limit}</script>")
    List<RuntimeBusinessRecord> query(@Param("serviceName") String serviceName,
                                      @Param("recordType") String recordType,
                                      @Param("recordKey") String recordKey,
                                      @Param("traceId") String traceId,
                                      @Param("limit") int limit);

    @Delete("<script>DELETE FROM runtime_business_record WHERE retention_until &lt; #{now} LIMIT #{limit}</script>")
    int deleteExpired(@Param("now") LocalDateTime now, @Param("limit") int limit);
}
