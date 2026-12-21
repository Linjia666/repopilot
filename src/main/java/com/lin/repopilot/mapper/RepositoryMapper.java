package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.RepositoryEntity;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface RepositoryMapper {

    @Insert("INSERT INTO repository (owner, name, full_name, html_url, default_branch, size_kb) "
            + "VALUES (#{owner}, #{name}, #{fullName}, #{htmlUrl}, #{defaultBranch}, #{sizeKb})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(RepositoryEntity entity);

    @Select("SELECT * FROM repository WHERE id = #{id}")
    RepositoryEntity findById(@Param("id") Long id);

    @Select("SELECT * FROM repository WHERE owner = #{owner} AND name = #{name}")
    RepositoryEntity findByOwnerAndName(@Param("owner") String owner, @Param("name") String name);

    @Select("SELECT * FROM repository ORDER BY id DESC")
    List<RepositoryEntity> findAll();

    @Update("UPDATE repository SET full_name = #{fullName}, html_url = #{htmlUrl}, "
            + "default_branch = #{defaultBranch}, size_kb = #{sizeKb}, updated_at = NOW() WHERE id = #{id}")
    int updateMetadata(RepositoryEntity entity);

    @Delete("DELETE FROM repository WHERE id = #{id}")
    int deleteById(@Param("id") Long id);
}
