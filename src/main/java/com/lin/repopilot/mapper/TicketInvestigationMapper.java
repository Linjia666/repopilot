package com.lin.repopilot.mapper;

import com.lin.repopilot.model.dto.TicketInvestigationView;
import com.lin.repopilot.model.entity.TicketInvestigation;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface TicketInvestigationMapper {

    @Insert("INSERT INTO ticket_investigation (ticket_id, investigation_task_id, relation_type, created_by) "
            + "VALUES (#{ticketId}, #{investigationTaskId}, #{relationType}, #{createdBy})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(TicketInvestigation relation);

    @Select("SELECT * FROM ticket_investigation WHERE ticket_id = #{ticketId} ORDER BY id DESC LIMIT 1")
    TicketInvestigation findLatestByTicketId(@Param("ticketId") Long ticketId);

    @Select("SELECT t.report_json FROM ticket_investigation ti "
            + "JOIN investigation_task t ON t.id = ti.investigation_task_id "
            + "WHERE ti.ticket_id = #{ticketId} AND t.status = 'CONCLUDED' AND t.report_json IS NOT NULL "
            + "ORDER BY ti.id DESC LIMIT 1")
    String findLatestConcludedReportJson(@Param("ticketId") Long ticketId);

    @Select("SELECT COUNT(*) FROM ticket_investigation WHERE ticket_id = #{ticketId}")
    int countByTicketId(@Param("ticketId") Long ticketId);

    @Select("SELECT ticket_id FROM ticket_investigation WHERE investigation_task_id = #{taskId} ORDER BY id ASC LIMIT 1")
    Long findTicketIdByTaskId(@Param("taskId") Long taskId);

    @Select("SELECT ti.id AS id, ti.ticket_id AS ticketId, ti.investigation_task_id AS investigationTaskId, "
            + "ti.relation_type AS relationType, ti.created_by AS createdBy, ti.created_at AS createdAt, "
            + "t.status AS taskStatus, t.question AS question, t.error_code AS errorCode, "
            + "t.error_message AS errorMessage, t.step_count AS stepCount, t.duration_ms AS durationMs, "
            + "t.created_at AS taskCreatedAt, t.started_at AS startedAt, t.finished_at AS finishedAt "
            + "FROM ticket_investigation ti JOIN investigation_task t ON t.id = ti.investigation_task_id "
            + "WHERE ti.ticket_id = #{ticketId} ORDER BY ti.id DESC")
    List<TicketInvestigationView> findViewsByTicketId(@Param("ticketId") Long ticketId);
}
