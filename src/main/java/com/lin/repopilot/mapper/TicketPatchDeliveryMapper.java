package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.TicketPatchDelivery;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * Append-only patch delivery records. At most one delivery exists per ticket (unique ticket_id);
 * download always reads the stored record and re-verifies the patch hash instead of trusting the
 * client or re-exporting an unreviewed patch.
 */
public interface TicketPatchDeliveryMapper {

    @Insert("INSERT INTO ticket_patch_delivery (ticket_id, review_id, patch_suggestion_id, patch_version, "
            + "patch_validation_id, diff_hash, filename, diff_bytes, delivered_by, delivered_at) "
            + "VALUES (#{ticketId}, #{reviewId}, #{patchSuggestionId}, #{patchVersion}, #{patchValidationId}, "
            + "#{diffHash}, #{filename}, #{diffBytes}, #{deliveredBy}, #{deliveredAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(TicketPatchDelivery delivery);

    @Select("SELECT * FROM ticket_patch_delivery WHERE ticket_id = #{ticketId} ORDER BY id DESC LIMIT 1")
    TicketPatchDelivery findLatestByTicketId(@Param("ticketId") Long ticketId);

    @Select("SELECT * FROM ticket_patch_delivery WHERE ticket_id = #{ticketId} ORDER BY id DESC")
    List<TicketPatchDelivery> findByTicketId(@Param("ticketId") Long ticketId);
}
