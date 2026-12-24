package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.ImpactItem;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface ImpactItemMapper {

    @Insert("<script>INSERT INTO impact_item (analysis_id, item_status, category, title, detail, evidence_file, "
            + "evidence_start_line, evidence_end_line, evidence_index_job_id, evidence_ref, related_module_id, "
            + "related_module_name, related_asset_id, related_asset_name, confirmed_by, confirmed_at) VALUES "
            + "<foreach collection='list' item='i' separator=','>"
            + "(#{i.analysisId}, #{i.itemStatus}, #{i.category}, #{i.title}, #{i.detail}, #{i.evidenceFile}, "
            + "#{i.evidenceStartLine}, #{i.evidenceEndLine}, #{i.evidenceIndexJobId}, #{i.evidenceRef}, "
            + "#{i.relatedModuleId}, #{i.relatedModuleName}, #{i.relatedAssetId}, #{i.relatedAssetName}, "
            + "#{i.confirmedBy}, #{i.confirmedAt})</foreach></script>")
    int batchInsert(@Param("list") List<ImpactItem> list);

    @Select("SELECT * FROM impact_item WHERE analysis_id = #{analysisId} ORDER BY id ASC")
    List<ImpactItem> findByAnalysisId(@Param("analysisId") Long analysisId);

    @Select("SELECT * FROM impact_item WHERE id = #{id} AND analysis_id = #{analysisId}")
    ImpactItem findByIdAndAnalysisId(@Param("id") Long id, @Param("analysisId") Long analysisId);

    @Update("UPDATE impact_item SET item_status = 'HUMAN_CONFIRMED', confirmed_by = #{confirmedBy}, "
            + "confirmed_at = #{confirmedAt} WHERE id = #{id} AND analysis_id = #{analysisId} "
            + "AND item_status = 'LLM_INFERENCE'")
    int confirm(@Param("id") Long id, @Param("analysisId") Long analysisId,
                @Param("confirmedBy") String confirmedBy, @Param("confirmedAt") LocalDateTime confirmedAt);
}
