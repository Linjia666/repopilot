package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.EventIngest;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface EventIngestMapper {

    @Insert("INSERT INTO event_ingest (event_id, payload_hash, service_name, severity, event_type, error_type, "
            + "anomaly_code, error_fingerprint, fingerprint_source, merge_key, trace_id, environment, occurred_at, "
            + "title, description, stack_log, business_context_json, redaction_applied, status, decision_reason, "
            + "primary_event_id, ticket_id, merge_count, retry_count) VALUES (#{eventId}, #{payloadHash}, "
            + "#{serviceName}, #{severity}, #{eventType}, #{errorType}, #{anomalyCode}, #{errorFingerprint}, "
            + "#{fingerprintSource}, #{mergeKey}, #{traceId}, #{environment}, #{occurredAt}, #{title}, "
            + "#{description}, #{stackLog}, #{businessContextJson}, #{redactionApplied}, #{status}, "
            + "#{decisionReason}, #{primaryEventId}, #{ticketId}, #{mergeCount}, #{retryCount})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(EventIngest event);

    @Select("SELECT * FROM event_ingest WHERE id = #{id}")
    EventIngest findById(@Param("id") Long id);

    @Select("SELECT * FROM event_ingest WHERE event_id = #{eventId}")
    EventIngest findByEventId(@Param("eventId") String eventId);

    @Select("SELECT * FROM event_ingest WHERE merge_key = #{mergeKey} "
            + "AND status = 'TICKET_CREATED' AND ticket_id IS NOT NULL "
            + "AND created_at >= #{since} ORDER BY id ASC LIMIT 1")
    EventIngest findActiveMergeCandidate(@Param("mergeKey") String mergeKey,
                                         @Param("since") LocalDateTime since);

    @Update("UPDATE event_ingest SET merge_count = merge_count + 1, updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{id} AND status IN ('TICKET_CREATED','MERGED')")
    int incrementMergeCount(@Param("id") Long id);

    @Update("UPDATE event_ingest SET status = #{status}, decision_reason = #{decisionReason}, "
            + "primary_event_id = #{primaryEventId}, ticket_id = #{ticketId}, merge_count = #{mergeCount}, "
            + "last_error_code = NULL, last_error_message = NULL, updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{id}")
    int updateDecision(EventIngest event);

    @Update("UPDATE event_ingest SET status = 'FAILED', retry_count = retry_count + 1, "
            + "last_error_code = #{errorCode}, last_error_message = #{errorMessage}, "
            + "updated_at = CURRENT_TIMESTAMP WHERE id = #{id}")
    int markFailed(@Param("id") Long id, @Param("errorCode") String errorCode,
                   @Param("errorMessage") String errorMessage);

    @Update("UPDATE event_ingest SET status = 'RECEIVED', updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{id} AND status = 'FAILED'")
    int markRetrying(@Param("id") Long id);

    @Select("SELECT * FROM event_ingest WHERE status = 'FAILED' AND retry_count < #{maxRetries} ORDER BY id ASC LIMIT #{limit}")
    List<EventIngest> findRetryable(@Param("maxRetries") int maxRetries, @Param("limit") int limit);

    @Update("UPDATE event_ingest SET status = 'FAILED', last_error_code = 'STALE_RECEIVED', "
            + "last_error_message = '进程重启，待重试', updated_at = CURRENT_TIMESTAMP "
            + "WHERE status = 'RECEIVED' AND created_at < #{cutoff}")
    int markStaleReceived(@Param("cutoff") LocalDateTime cutoff);

    @Select("<script>SELECT COUNT(*) FROM event_ingest WHERE 1=1 "
            + "<if test='status != null'>AND status = #{status} </if>"
            + "<if test='serviceName != null'>AND service_name = #{serviceName} </if>"
            + "<if test='severity != null'>AND severity = #{severity} </if>"
            + "<if test='ticketId != null'>AND ticket_id = #{ticketId} </if>"
            + "<if test='keyword != null'>AND (LOCATE(#{keyword}, event_id) &gt; 0 "
            + "OR LOCATE(#{keyword}, service_name) &gt; 0 OR LOCATE(#{keyword}, trace_id) &gt; 0 "
            + "OR LOCATE(#{keyword}, title) &gt; 0) </if>"
            + "</script>")
    long countPage(@Param("status") String status, @Param("serviceName") String serviceName,
                   @Param("severity") String severity, @Param("ticketId") Long ticketId,
                   @Param("keyword") String keyword);

    @Select("<script>SELECT * FROM event_ingest WHERE 1=1 "
            + "<if test='status != null'>AND status = #{status} </if>"
            + "<if test='serviceName != null'>AND service_name = #{serviceName} </if>"
            + "<if test='severity != null'>AND severity = #{severity} </if>"
            + "<if test='ticketId != null'>AND ticket_id = #{ticketId} </if>"
            + "<if test='keyword != null'>AND (LOCATE(#{keyword}, event_id) &gt; 0 "
            + "OR LOCATE(#{keyword}, service_name) &gt; 0 OR LOCATE(#{keyword}, trace_id) &gt; 0 "
            + "OR LOCATE(#{keyword}, title) &gt; 0) </if>"
            + "ORDER BY id DESC LIMIT #{offset}, #{size}</script>")
    List<EventIngest> findPage(@Param("status") String status, @Param("serviceName") String serviceName,
                               @Param("severity") String severity, @Param("ticketId") Long ticketId,
                               @Param("keyword") String keyword, @Param("offset") long offset,
                               @Param("size") int size);
}
