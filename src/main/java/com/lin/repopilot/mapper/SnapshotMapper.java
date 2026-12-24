package com.lin.repopilot.mapper;

import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface SnapshotMapper {

    @Insert("INSERT INTO repository_snapshot (repository_id, commit_sha, branch, workspace_path, file_count, total_bytes) "
            + "VALUES (#{repositoryId}, #{commitSha}, #{branch}, #{workspacePath}, #{fileCount}, #{totalBytes})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(RepositorySnapshot snapshot);

    @Select("SELECT * FROM repository_snapshot WHERE id = #{id}")
    RepositorySnapshot findById(@Param("id") Long id);

    @Select("SELECT * FROM repository_snapshot WHERE repository_id = #{repositoryId} AND commit_sha = #{commitSha}")
    RepositorySnapshot findByRepoAndSha(@Param("repositoryId") Long repositoryId, @Param("commitSha") String commitSha);

    @Select("SELECT * FROM repository_snapshot WHERE repository_id = #{repositoryId} ORDER BY id DESC")
    List<RepositorySnapshot> findByRepositoryId(@Param("repositoryId") Long repositoryId);

    @Select("SELECT * FROM repository_snapshot WHERE repository_id = #{repositoryId} ORDER BY id DESC LIMIT 1")
    RepositorySnapshot findLatestByRepositoryId(@Param("repositoryId") Long repositoryId);

    @Select("SELECT * FROM repository_snapshot WHERE repository_id = #{repositoryId} "
            + "AND commit_sha LIKE CONCAT(#{prefix}, '%') ORDER BY id DESC")
    List<RepositorySnapshot> findByRepositoryIdAndCommitPrefix(@Param("repositoryId") Long repositoryId,
                                                               @Param("prefix") String prefix);

    @Select("SELECT COUNT(*) FROM repository_snapshot WHERE repository_id = #{repositoryId}")
    int countByRepositoryId(@Param("repositoryId") Long repositoryId);

    @Select("SELECT workspace_path FROM repository_snapshot")
    List<String> findAllWorkspacePaths();
}
