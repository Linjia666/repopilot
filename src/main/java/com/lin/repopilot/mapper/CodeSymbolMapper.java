package com.lin.repopilot.mapper;

import com.lin.repopilot.model.dto.ImpactSymbol;
import com.lin.repopilot.model.dto.SymbolDefinitionView;
import com.lin.repopilot.model.entity.CodeSymbol;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface CodeSymbolMapper {

    String SYMBOL_VIEW_COLUMNS = "s.id AS id, s.index_job_id AS indexJobId, s.file_id AS fileId, "
            + "f.path AS filePath, s.parent_symbol_id AS parentSymbolId, s.kind AS kind, s.name AS name, "
            + "s.qualified_name AS qualifiedName, s.signature AS signature, "
            + "s.qualified_signature AS qualifiedSignature, s.visibility AS visibility, "
            + "s.start_line AS startLine, s.end_line AS endLine";

    String DEFINITION_FILTERS = "<if test='exactName != null'> AND s.name = #{exactName}</if>"
            + "<if test='nameFragmentLower != null'> AND LOCATE(#{nameFragmentLower}, LOWER(s.name)) &gt; 0</if>"
            + "<if test='kind != null'> AND s.kind = #{kind}</if>";

    @Insert("INSERT INTO code_symbol (index_job_id, file_id, parent_symbol_id, kind, name, qualified_name, "
            + "signature, qualified_signature, visibility, start_line, end_line) VALUES "
            + "(#{indexJobId}, #{fileId}, #{parentSymbolId}, #{kind}, #{name}, #{qualifiedName}, #{signature}, "
            + "#{qualifiedSignature}, #{visibility}, #{startLine}, #{endLine})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(CodeSymbol symbol);

    @Select("SELECT " + SYMBOL_VIEW_COLUMNS + " FROM code_symbol s JOIN indexed_file f ON f.id = s.file_id "
            + "WHERE s.id = #{id} AND s.index_job_id = #{jobId}")
    SymbolDefinitionView findViewInJob(@Param("jobId") Long jobId, @Param("id") Long id);

    @Select("<script>SELECT " + SYMBOL_VIEW_COLUMNS
            + " FROM code_symbol s JOIN indexed_file f ON f.id = s.file_id "
            + "WHERE s.index_job_id = #{jobId}" + DEFINITION_FILTERS
            + " ORDER BY f.path, s.start_line, s.id LIMIT #{size} OFFSET #{offset}</script>")
    List<SymbolDefinitionView> findDefinitions(@Param("jobId") Long jobId,
                                               @Param("exactName") String exactName,
                                               @Param("nameFragmentLower") String nameFragmentLower,
                                               @Param("kind") String kind,
                                               @Param("size") int size, @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*) FROM code_symbol s WHERE s.index_job_id = #{jobId}"
            + DEFINITION_FILTERS + "</script>")
    long countDefinitions(@Param("jobId") Long jobId,
                          @Param("exactName") String exactName,
                          @Param("nameFragmentLower") String nameFragmentLower,
                          @Param("kind") String kind);

    @Select("SELECT " + SYMBOL_VIEW_COLUMNS + " FROM code_symbol s JOIN indexed_file f ON f.id = s.file_id "
            + "WHERE s.index_job_id = #{jobId} AND (LOCATE(#{qLower}, LOWER(s.name)) > 0 "
            + "OR LOCATE(#{qLower}, LOWER(s.qualified_name)) > 0) "
            + "ORDER BY s.name, f.path, s.start_line, s.id LIMIT #{limit}")
    List<SymbolDefinitionView> search(@Param("jobId") Long jobId, @Param("qLower") String qLower,
                                      @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM code_symbol s WHERE s.index_job_id = #{jobId} "
            + "AND (LOCATE(#{qLower}, LOWER(s.name)) > 0 OR LOCATE(#{qLower}, LOWER(s.qualified_name)) > 0)")
    long countSearch(@Param("jobId") Long jobId, @Param("qLower") String qLower);

    @Select("SELECT COUNT(*) FROM code_symbol s JOIN indexed_file f ON f.id = s.file_id "
            + "WHERE s.index_job_id = #{jobId} AND f.path = #{filePath} AND s.qualified_name = #{qualifiedName}")
    long countByJobPathAndQualifiedName(@Param("jobId") Long jobId, @Param("filePath") String filePath,
                                        @Param("qualifiedName") String qualifiedName);

    @Select("SELECT s.id AS id, s.file_id AS fileId, f.path AS filePath, s.kind AS kind, s.name AS name, "
            + "s.qualified_name AS qualifiedName, s.start_line AS startLine, s.end_line AS endLine "
            + "FROM code_symbol s JOIN indexed_file f ON f.id = s.file_id "
            + "WHERE s.index_job_id = #{jobId} AND f.path = #{filePath} AND s.qualified_name = #{qualifiedName} "
            + "ORDER BY s.start_line, s.id LIMIT #{limit}")
    List<ImpactSymbol> findByJobFilePathAndQualifiedName(@Param("jobId") Long jobId,
                                                         @Param("filePath") String filePath,
                                                         @Param("qualifiedName") String qualifiedName,
                                                         @Param("limit") int limit);

    @Select("SELECT s.id AS id, s.file_id AS fileId, f.path AS filePath, s.kind AS kind, s.name AS name, "
            + "s.qualified_name AS qualifiedName, s.start_line AS startLine, s.end_line AS endLine "
            + "FROM code_symbol s JOIN indexed_file f ON f.id = s.file_id "
            + "WHERE s.index_job_id = #{jobId} AND s.file_id = #{fileId} "
            + "AND s.start_line <= #{endLine} AND s.end_line >= #{startLine} "
            + "ORDER BY s.start_line, s.id LIMIT #{limit}")
    List<ImpactSymbol> findOverlappingInFile(@Param("jobId") Long jobId, @Param("fileId") Long fileId,
                                             @Param("startLine") int startLine, @Param("endLine") int endLine,
                                             @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM code_symbol WHERE index_job_id = #{jobId} AND name = #{name} "
            + "AND kind IN ('METHOD', 'CONSTRUCTOR')")
    long countCallableByName(@Param("jobId") Long jobId, @Param("name") String name);

    @Select("SELECT COUNT(*) FROM code_symbol WHERE index_job_id = #{jobId} AND name = #{name} "
            + "AND kind IN ('CLASS', 'INTERFACE', 'ENUM', 'RECORD', 'ANNOTATION')")
    long countTypeByName(@Param("jobId") Long jobId, @Param("name") String name);

    @Select("SELECT MIN(s.start_line) FROM code_symbol s JOIN indexed_file f ON f.id = s.file_id "
            + "WHERE s.index_job_id = #{jobId} AND f.path = #{filePath} AND s.name = #{name} "
            + "AND s.kind IN ('CLASS', 'INTERFACE', 'ENUM', 'RECORD', 'ANNOTATION')")
    Integer findTypeStartLine(@Param("jobId") Long jobId, @Param("filePath") String filePath,
                              @Param("name") String name);

    @Delete("DELETE FROM code_symbol WHERE index_job_id = #{jobId}")
    int deleteByIndexJobId(@Param("jobId") Long jobId);
}
