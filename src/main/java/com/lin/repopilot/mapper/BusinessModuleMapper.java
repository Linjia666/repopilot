package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.BusinessModule;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface BusinessModuleMapper {

    @Insert("INSERT INTO business_module (repository_id, name, summary, description, owner, created_by, updated_by, "
            + "lock_version) VALUES (#{repositoryId}, #{name}, #{summary}, #{description}, #{owner}, #{createdBy}, "
            + "#{updatedBy}, 0)")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(BusinessModule module);

    @Select("SELECT * FROM business_module WHERE id = #{id}")
    BusinessModule findById(@Param("id") Long id);

    @Select("SELECT * FROM business_module WHERE repository_id = #{repositoryId} AND name = #{name}")
    BusinessModule findByRepositoryIdAndName(@Param("repositoryId") Long repositoryId, @Param("name") String name);

    @Select("SELECT * FROM business_module WHERE repository_id = #{repositoryId} ORDER BY id ASC")
    List<BusinessModule> findByRepositoryId(@Param("repositoryId") Long repositoryId);

    @Update("UPDATE business_module SET name = #{m.name}, summary = #{m.summary}, description = #{m.description}, "
            + "owner = #{m.owner}, updated_by = #{m.updatedBy}, lock_version = lock_version + 1 "
            + "WHERE id = #{m.id} AND lock_version = #{expectedLockVersion}")
    int update(@Param("m") BusinessModule module, @Param("expectedLockVersion") int expectedLockVersion);

    @Delete("DELETE FROM business_module WHERE id = #{id}")
    int deleteById(@Param("id") Long id);

    @Select("<script>SELECT * FROM business_module WHERE repository_id = #{repositoryId} "
            + "<if test='keywordLower != null'>AND (LOCATE(#{keywordLower}, LOWER(name)) &gt; 0 "
            + "OR LOCATE(#{keywordLower}, LOWER(COALESCE(summary, ''))) &gt; 0 "
            + "OR LOCATE(#{keywordLower}, LOWER(COALESCE(owner, ''))) &gt; 0) </if>"
            + "ORDER BY id DESC LIMIT #{offset}, #{size}</script>")
    List<BusinessModule> findPage(@Param("repositoryId") Long repositoryId,
                                  @Param("keywordLower") String keywordLower,
                                  @Param("offset") long offset, @Param("size") int size);

    @Select("<script>SELECT COUNT(*) FROM business_module WHERE repository_id = #{repositoryId} "
            + "<if test='keywordLower != null'>AND (LOCATE(#{keywordLower}, LOWER(name)) &gt; 0 "
            + "OR LOCATE(#{keywordLower}, LOWER(COALESCE(summary, ''))) &gt; 0 "
            + "OR LOCATE(#{keywordLower}, LOWER(COALESCE(owner, ''))) &gt; 0) </if>"
            + "</script>")
    long countPage(@Param("repositoryId") Long repositoryId,
                   @Param("keywordLower") String keywordLower);
}
