package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.KnowledgeRef;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Reference rows attached to knowledge entries; only cascade from knowledge_entry. */
public interface KnowledgeRefMapper {

    @Insert("<script>INSERT INTO knowledge_ref (knowledge_id, ref_type, ref_id, ref_label, sort_order) VALUES "
            + "<foreach collection='refs' item='r' separator=','>"
            + "(#{r.knowledgeId}, #{r.refType}, #{r.refId}, #{r.refLabel}, #{r.sortOrder})"
            + "</foreach></script>")
    int insertBatch(@Param("refs") List<KnowledgeRef> refs);

    @Select("SELECT * FROM knowledge_ref WHERE knowledge_id = #{knowledgeId} ORDER BY sort_order ASC, id ASC")
    List<KnowledgeRef> findByKnowledgeId(@Param("knowledgeId") Long knowledgeId);

    @Select("<script>SELECT * FROM knowledge_ref WHERE knowledge_id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "ORDER BY knowledge_id ASC, sort_order ASC, id ASC</script>")
    List<KnowledgeRef> findByKnowledgeIds(@Param("ids") List<Long> ids);
}
