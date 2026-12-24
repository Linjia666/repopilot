package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.BusinessAsset;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface BusinessAssetMapper {

    @Insert("INSERT INTO business_asset (module_id, asset_type, name, identifier, detail, url, created_by, updated_by) "
            + "VALUES (#{moduleId}, #{assetType}, #{name}, #{identifier}, #{detail}, #{url}, #{createdBy}, #{updatedBy})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(BusinessAsset asset);

    @Select("SELECT * FROM business_asset WHERE id = #{id} AND module_id = #{moduleId}")
    BusinessAsset findByIdAndModuleId(@Param("id") Long id, @Param("moduleId") Long moduleId);

    @Select("SELECT * FROM business_asset WHERE module_id = #{moduleId} AND asset_type = #{assetType} "
            + "AND name = #{name}")
    BusinessAsset findByNaturalKey(@Param("moduleId") Long moduleId, @Param("assetType") String assetType,
                                   @Param("name") String name);

    @Select("SELECT * FROM business_asset WHERE module_id = #{moduleId} ORDER BY id ASC")
    List<BusinessAsset> findByModuleId(@Param("moduleId") Long moduleId);

    @Select("SELECT COUNT(*) FROM business_asset WHERE module_id = #{moduleId}")
    long countByModuleId(@Param("moduleId") Long moduleId);

    @Update("UPDATE business_asset SET asset_type = #{a.assetType}, name = #{a.name}, "
            + "identifier = #{a.identifier}, detail = #{a.detail}, url = #{a.url}, updated_by = #{a.updatedBy} "
            + "WHERE id = #{a.id} AND module_id = #{a.moduleId}")
    int update(@Param("a") BusinessAsset asset);

    @Delete("DELETE FROM business_asset WHERE id = #{id} AND module_id = #{moduleId}")
    int deleteByIdAndModuleId(@Param("id") Long id, @Param("moduleId") Long moduleId);
}
