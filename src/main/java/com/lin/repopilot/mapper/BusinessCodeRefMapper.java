package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.BusinessCodeRef;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface BusinessCodeRefMapper {

    @Insert("INSERT INTO business_code_ref (module_id, file_path, qualified_name, ref_key, validation_status, "
            + "validated_snapshot_id, validated_index_job_id, validated_at, created_by, updated_by) "
            + "VALUES (#{moduleId}, #{filePath}, #{qualifiedName}, #{refKey}, #{validationStatus}, "
            + "#{validatedSnapshotId}, #{validatedIndexJobId}, #{validatedAt}, #{createdBy}, #{updatedBy})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(BusinessCodeRef ref);

    @Select("SELECT * FROM business_code_ref WHERE id = #{id} AND module_id = #{moduleId}")
    BusinessCodeRef findByIdAndModuleId(@Param("id") Long id, @Param("moduleId") Long moduleId);

    @Select("SELECT * FROM business_code_ref WHERE module_id = #{moduleId} AND ref_key = #{refKey}")
    BusinessCodeRef findByModuleIdAndRefKey(@Param("moduleId") Long moduleId, @Param("refKey") String refKey);

    @Select("SELECT * FROM business_code_ref WHERE module_id = #{moduleId} ORDER BY id ASC")
    List<BusinessCodeRef> findByModuleId(@Param("moduleId") Long moduleId);

    @Select("SELECT COUNT(*) FROM business_code_ref WHERE module_id = #{moduleId}")
    long countByModuleId(@Param("moduleId") Long moduleId);

    @Update("UPDATE business_code_ref SET file_path = #{r.filePath}, qualified_name = #{r.qualifiedName}, "
            + "ref_key = #{r.refKey}, validation_status = #{r.validationStatus}, "
            + "validated_snapshot_id = #{r.validatedSnapshotId}, validated_index_job_id = #{r.validatedIndexJobId}, "
            + "validated_at = #{r.validatedAt}, updated_by = #{r.updatedBy} "
            + "WHERE id = #{r.id} AND module_id = #{r.moduleId}")
    int update(@Param("r") BusinessCodeRef ref);

    @Update("UPDATE business_code_ref SET validation_status = #{validationStatus}, "
            + "validated_snapshot_id = #{validatedSnapshotId}, validated_index_job_id = #{validatedIndexJobId}, "
            + "validated_at = #{validatedAt} WHERE id = #{id} AND module_id = #{moduleId}")
    int updateValidation(@Param("id") Long id, @Param("moduleId") Long moduleId,
                         @Param("validationStatus") String validationStatus,
                         @Param("validatedSnapshotId") Long validatedSnapshotId,
                         @Param("validatedIndexJobId") Long validatedIndexJobId,
                         @Param("validatedAt") java.time.LocalDateTime validatedAt);

    @Delete("DELETE FROM business_code_ref WHERE id = #{id} AND module_id = #{moduleId}")
    int deleteByIdAndModuleId(@Param("id") Long id, @Param("moduleId") Long moduleId);
}
