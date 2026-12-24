package com.lin.repopilot.mapper;

import com.lin.repopilot.model.dto.LinkedTicketView;
import com.lin.repopilot.model.entity.TicketBusinessModule;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface TicketBusinessModuleMapper {

    @Insert("INSERT INTO ticket_business_module (ticket_id, module_id, created_by) "
            + "VALUES (#{ticketId}, #{moduleId}, #{createdBy})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(TicketBusinessModule link);

    @Select("SELECT COUNT(*) FROM ticket_business_module WHERE ticket_id = #{ticketId} AND module_id = #{moduleId}")
    int countByTicketIdAndModuleId(@Param("ticketId") Long ticketId, @Param("moduleId") Long moduleId);

    @Select("SELECT COUNT(*) FROM ticket_business_module WHERE ticket_id = #{ticketId}")
    int countByTicketId(@Param("ticketId") Long ticketId);

    @Select("SELECT COUNT(*) FROM ticket_business_module WHERE module_id = #{moduleId}")
    int countByModuleId(@Param("moduleId") Long moduleId);

    @Select("SELECT COUNT(*) FROM ticket_business_module l JOIN bug_ticket t ON t.id = l.ticket_id "
            + "WHERE l.module_id = #{moduleId} AND t.deleted_at IS NULL")
    int countActiveByModuleId(@Param("moduleId") Long moduleId);

    @Delete("DELETE FROM ticket_business_module WHERE module_id = #{moduleId}")
    int deleteByModuleId(@Param("moduleId") Long moduleId);

    @Select("SELECT * FROM ticket_business_module WHERE ticket_id = #{ticketId} ORDER BY id ASC")
    List<TicketBusinessModule> findByTicketId(@Param("ticketId") Long ticketId);

    @Select("SELECT * FROM ticket_business_module WHERE module_id = #{moduleId} ORDER BY id ASC")
    List<TicketBusinessModule> findByModuleId(@Param("moduleId") Long moduleId);

    @Delete("DELETE FROM ticket_business_module WHERE ticket_id = #{ticketId} AND module_id = #{moduleId}")
    int deleteByTicketIdAndModuleId(@Param("ticketId") Long ticketId, @Param("moduleId") Long moduleId);

    @Select("SELECT t.id AS ticketId, t.ticket_no AS ticketNo, t.title AS title, t.status AS status, "
            + "t.priority AS priority, t.bug_type AS bugType, t.repository_id AS repositoryId, "
            + "t.deleted_at AS deletedAt, l.created_by AS linkedBy, l.created_at AS linkedAt "
            + "FROM ticket_business_module l JOIN bug_ticket t ON t.id = l.ticket_id "
            + "WHERE l.module_id = #{moduleId} ORDER BY l.id DESC")
    List<LinkedTicketView> findLinkedTicketsByModuleId(@Param("moduleId") Long moduleId);
}
