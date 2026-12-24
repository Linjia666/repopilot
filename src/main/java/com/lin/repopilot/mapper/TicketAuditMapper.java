package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.TicketAudit;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * Append-only business audit. Only INSERT and SELECT are provided on purpose: there is no update
 * or delete path for audit rows.
 */
public interface TicketAuditMapper {

    @Insert("INSERT INTO ticket_audit (ticket_id, entity_type, entity_id, action, from_state, to_state, "
            + "actor_type, actor, detail_json) VALUES (#{ticketId}, #{entityType}, #{entityId}, #{action}, "
            + "#{fromState}, #{toState}, #{actorType}, #{actor}, #{detailJson})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(TicketAudit audit);

    @Select("SELECT * FROM ticket_audit WHERE ticket_id = #{ticketId} ORDER BY id DESC LIMIT #{limit}")
    List<TicketAudit> findByTicketId(@Param("ticketId") Long ticketId, @Param("limit") int limit);
}
