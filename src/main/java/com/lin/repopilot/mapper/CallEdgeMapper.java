package com.lin.repopilot.mapper;

import com.lin.repopilot.model.dto.CallEdgeLineView;
import com.lin.repopilot.model.dto.CallEdgeView;
import com.lin.repopilot.model.dto.ResolvedCallEdge;
import com.lin.repopilot.model.entity.CallEdge;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface CallEdgeMapper {

    String CALLER_JOIN_COLUMNS = "JOIN code_symbol cs ON cs.id = e.caller_symbol_id "
            + "JOIN indexed_file csf ON csf.id = cs.file_id "
            + "JOIN indexed_file cf ON cf.id = e.call_file_id ";

    @Insert("<script>INSERT INTO call_edge (index_job_id, caller_symbol_id, callee_symbol_id, callee_name, "
            + "callee_signature, callee_qualified_name, call_file_id, call_line, resolution_status) VALUES "
            + "<foreach collection='list' item='e' separator=','>"
            + "(#{e.indexJobId}, #{e.callerSymbolId}, #{e.calleeSymbolId}, #{e.calleeName}, #{e.calleeSignature}, "
            + "#{e.calleeQualifiedName}, #{e.callFileId}, #{e.callLine}, #{e.resolutionStatus})"
            + "</foreach></script>")
    int batchInsert(@Param("list") List<CallEdge> list);

    @Select("SELECT e.id AS id, e.caller_symbol_id AS callerSymbolId, cs.kind AS callerKind, "
            + "cs.name AS callerName, cs.qualified_name AS callerQualifiedName, "
            + "cs.signature AS callerSignature, csf.path AS callerFilePath, cs.start_line AS callerStartLine, "
            + "e.callee_symbol_id AS calleeSymbolId, e.callee_name AS calleeName, "
            + "e.callee_signature AS calleeSignature, e.callee_qualified_name AS calleeQualifiedName, "
            + "cf.path AS callFilePath, e.call_line AS callLine, e.resolution_status AS resolutionStatus "
            + "FROM call_edge e " + CALLER_JOIN_COLUMNS
            + "WHERE e.index_job_id = #{jobId} AND e.callee_symbol_id = #{symbolId} "
            + "ORDER BY cf.path, e.call_line, e.id LIMIT #{size} OFFSET #{offset}")
    List<CallEdgeView> findCallers(@Param("jobId") Long jobId, @Param("symbolId") Long symbolId,
                                   @Param("size") int size, @Param("offset") long offset);

    @Select("SELECT COUNT(*) FROM call_edge e WHERE e.index_job_id = #{jobId} AND e.callee_symbol_id = #{symbolId}")
    long countCallers(@Param("jobId") Long jobId, @Param("symbolId") Long symbolId);

    @Select("SELECT e.id AS id, e.caller_symbol_id AS callerSymbolId, cs.kind AS callerKind, "
            + "cs.name AS callerName, cs.qualified_name AS callerQualifiedName, "
            + "cs.signature AS callerSignature, csf.path AS callerFilePath, cs.start_line AS callerStartLine, "
            + "e.callee_symbol_id AS calleeSymbolId, cs2.kind AS calleeKind, "
            + "COALESCE(cs2.name, e.callee_name) AS calleeName, e.callee_signature AS calleeSignature, "
            + "e.callee_qualified_name AS calleeQualifiedName, csf2.path AS calleeFilePath, "
            + "cs2.start_line AS calleeStartLine, cf.path AS callFilePath, e.call_line AS callLine, "
            + "e.resolution_status AS resolutionStatus "
            + "FROM call_edge e " + CALLER_JOIN_COLUMNS
            + "LEFT JOIN code_symbol cs2 ON cs2.id = e.callee_symbol_id "
            + "LEFT JOIN indexed_file csf2 ON csf2.id = cs2.file_id "
            + "WHERE e.index_job_id = #{jobId} AND e.caller_symbol_id = #{symbolId} "
            + "ORDER BY cf.path, e.call_line, e.id LIMIT #{size} OFFSET #{offset}")
    List<CallEdgeView> findCallees(@Param("jobId") Long jobId, @Param("symbolId") Long symbolId,
                                   @Param("size") int size, @Param("offset") long offset);

    @Select("SELECT COUNT(*) FROM call_edge e WHERE e.index_job_id = #{jobId} AND e.caller_symbol_id = #{symbolId}")
    long countCallees(@Param("jobId") Long jobId, @Param("symbolId") Long symbolId);

    @Select("SELECT e.id AS id, e.caller_symbol_id AS callerSymbolId, e.callee_symbol_id AS calleeSymbolId, "
            + "callerSym.qualified_name AS callerQualifiedName, callerFile.path AS callerFilePath, "
            + "callerSym.start_line AS callerStartLine, callerSym.end_line AS callerEndLine, "
            + "calleeSym.qualified_name AS calleeQualifiedName, calleeFile.path AS calleeFilePath, "
            + "calleeSym.start_line AS calleeStartLine, calleeSym.end_line AS calleeEndLine, "
            + "cf.path AS callFilePath, e.call_line AS callLine "
            + "FROM call_edge e "
            + "JOIN code_symbol callerSym ON callerSym.id = e.caller_symbol_id "
            + "JOIN indexed_file callerFile ON callerFile.id = callerSym.file_id "
            + "JOIN code_symbol calleeSym ON calleeSym.id = e.callee_symbol_id "
            + "JOIN indexed_file calleeFile ON calleeFile.id = calleeSym.file_id "
            + "JOIN indexed_file cf ON cf.id = e.call_file_id "
            + "WHERE e.index_job_id = #{jobId} AND e.callee_symbol_id = #{symbolId} "
            + "AND e.resolution_status = 'RESOLVED' "
            + "AND e.caller_symbol_id IS NOT NULL AND e.callee_symbol_id IS NOT NULL "
            + "ORDER BY cf.path, e.call_line, e.id LIMIT #{limit}")
    List<ResolvedCallEdge> findResolvedCallers(@Param("jobId") Long jobId, @Param("symbolId") Long symbolId,
                                              @Param("limit") int limit);

    @Select("SELECT e.id AS id, e.caller_symbol_id AS callerSymbolId, e.callee_symbol_id AS calleeSymbolId, "
            + "callerSym.qualified_name AS callerQualifiedName, callerFile.path AS callerFilePath, "
            + "callerSym.start_line AS callerStartLine, callerSym.end_line AS callerEndLine, "
            + "calleeSym.qualified_name AS calleeQualifiedName, calleeFile.path AS calleeFilePath, "
            + "calleeSym.start_line AS calleeStartLine, calleeSym.end_line AS calleeEndLine, "
            + "cf.path AS callFilePath, e.call_line AS callLine "
            + "FROM call_edge e "
            + "JOIN code_symbol callerSym ON callerSym.id = e.caller_symbol_id "
            + "JOIN indexed_file callerFile ON callerFile.id = callerSym.file_id "
            + "JOIN code_symbol calleeSym ON calleeSym.id = e.callee_symbol_id "
            + "JOIN indexed_file calleeFile ON calleeFile.id = calleeSym.file_id "
            + "JOIN indexed_file cf ON cf.id = e.call_file_id "
            + "WHERE e.index_job_id = #{jobId} AND e.caller_symbol_id = #{symbolId} "
            + "AND e.resolution_status = 'RESOLVED' "
            + "AND e.caller_symbol_id IS NOT NULL AND e.callee_symbol_id IS NOT NULL "
            + "ORDER BY cf.path, e.call_line, e.id LIMIT #{limit}")
    List<ResolvedCallEdge> findResolvedCallees(@Param("jobId") Long jobId, @Param("symbolId") Long symbolId,
                                                @Param("limit") int limit);

    @Select("SELECT call_line AS callLine, callee_name AS calleeName, resolution_status AS resolutionStatus "
            + "FROM call_edge WHERE index_job_id = #{jobId} AND call_file_id = #{fileId} "
            + "AND call_line BETWEEN #{startLine} AND #{endLine} ORDER BY call_line, id")
    List<CallEdgeLineView> findByFileAndLineRange(
            @Param("jobId") Long jobId, @Param("fileId") Long fileId,
            @Param("startLine") int startLine, @Param("endLine") int endLine);

    @Select("SELECT COUNT(*) FROM call_edge WHERE index_job_id = #{jobId} AND callee_name = #{calleeName}")
    long countByJobAndCalleeName(@Param("jobId") Long jobId, @Param("calleeName") String calleeName);

    @Delete("DELETE FROM call_edge WHERE index_job_id = #{jobId}")
    int deleteByIndexJobId(@Param("jobId") Long jobId);
}
