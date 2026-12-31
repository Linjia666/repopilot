package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.AppUser;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface AppUserMapper {

    @Insert("INSERT INTO app_user (username, password_hash, role, enabled) "
            + "VALUES (#{username}, #{passwordHash}, #{role}, #{enabled})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(AppUser user);

    @Select("SELECT * FROM app_user WHERE id = #{id}")
    AppUser findById(@Param("id") Long id);

    @Select("SELECT * FROM app_user WHERE username = #{username}")
    AppUser findByUsername(@Param("username") String username);

    @Select("SELECT * FROM app_user ORDER BY id ASC")
    List<AppUser> findAll();

    @Select("SELECT COUNT(*) FROM app_user")
    long countAll();

    @Select("SELECT COUNT(*) FROM app_user WHERE role = 'ADMIN' AND enabled = 1")
    long countEnabledAdmins();

    @Update("UPDATE app_user SET role = #{role}, enabled = #{enabled} WHERE id = #{id}")
    int updateRoleAndEnabled(@Param("id") Long id, @Param("role") String role, @Param("enabled") boolean enabled);

    @Update("UPDATE app_user SET password_hash = #{passwordHash} WHERE id = #{id}")
    int updatePasswordHash(@Param("id") Long id, @Param("passwordHash") String passwordHash);
}
