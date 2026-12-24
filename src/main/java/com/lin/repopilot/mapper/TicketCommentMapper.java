package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.TicketComment;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface TicketCommentMapper {

    @Insert("INSERT INTO ticket_comment (ticket_id, author, comment_type, content) "
            + "VALUES (#{ticketId}, #{author}, #{commentType}, #{content})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(TicketComment comment);

    @Select("SELECT * FROM ticket_comment WHERE ticket_id = #{ticketId} ORDER BY id ASC")
    List<TicketComment> findByTicketId(@Param("ticketId") Long ticketId);

    @Select("SELECT * FROM ticket_comment WHERE id = #{id}")
    TicketComment findById(@Param("id") Long id);
}
