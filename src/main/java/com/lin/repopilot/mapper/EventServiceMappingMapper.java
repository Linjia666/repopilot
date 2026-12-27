package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.EventServiceMapping;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface EventServiceMappingMapper {

    @Insert("INSERT INTO event_service_mapping (service_name, repository_id, snapshot_id, enabled, "
            + "created_by, updated_by) VALUES (#{serviceName}, #{repositoryId}, #{snapshotId}, #{enabled}, "
            + "#{createdBy}, #{updatedBy})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(EventServiceMapping mapping);

    @Select("SELECT * FROM event_service_mapping WHERE id = #{id}")
    EventServiceMapping findById(@Param("id") Long id);

    @Select("SELECT * FROM event_service_mapping WHERE service_name = #{serviceName}")
    EventServiceMapping findByServiceName(@Param("serviceName") String serviceName);

    @Select("SELECT * FROM event_service_mapping ORDER BY id ASC")
    List<EventServiceMapping> findAll();

    @Update("UPDATE event_service_mapping SET repository_id = #{repositoryId}, snapshot_id = #{snapshotId}, "
            + "enabled = #{enabled}, updated_by = #{updatedBy}, updated_at = CURRENT_TIMESTAMP WHERE id = #{id}")
    int update(@Param("id") Long id, @Param("repositoryId") Long repositoryId,
               @Param("snapshotId") Long snapshotId, @Param("enabled") Boolean enabled,
               @Param("updatedBy") String updatedBy);
}
