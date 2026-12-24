package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Shared validation for business context text, assets and code references. All free text is
 * cleaned, secret-masked and length-checked (oversize is rejected, never truncated). Code
 * references are checked against the repository's latest snapshot + latest SUCCESS index job.
 */
@Component
public class BusinessContextSupport {

    public static final Set<String> ASSET_TYPES = Set.of("API", "DATA_TABLE", "PROCESS", "DOC_LINK");
    public static final String FOUND = "FOUND";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String NO_INDEX = "NO_INDEX";
    public static final String NO_SNAPSHOT = "NO_SNAPSHOT";

    public static final int MODULE_NAME_MAX = 100;
    public static final int MODULE_SUMMARY_MAX = 500;
    public static final int MODULE_DESCRIPTION_MAX = 5000;
    public static final int ACTOR_MAX = 64;
    public static final int ASSET_NAME_MAX = 200;
    public static final int ASSET_IDENTIFIER_MAX = 500;
    public static final int ASSET_DETAIL_MAX = 2000;
    public static final int ASSET_URL_MAX = 1000;
    public static final int CODE_PATH_MAX = 500;
    public static final int CODE_QUALIFIED_NAME_MAX = 300;

    private final TicketTextProcessor textProcessor;
    private final SnapshotMapper snapshotMapper;
    private final IndexJobMapper indexJobMapper;
    private final CodeSymbolMapper codeSymbolMapper;

    public BusinessContextSupport(TicketTextProcessor textProcessor, SnapshotMapper snapshotMapper,
                                  IndexJobMapper indexJobMapper, CodeSymbolMapper codeSymbolMapper) {
        this.textProcessor = textProcessor;
        this.snapshotMapper = snapshotMapper;
        this.indexJobMapper = indexJobMapper;
        this.codeSymbolMapper = codeSymbolMapper;
    }

    public String requireActor(String raw, String label) {
        return textProcessor.requireActor(raw, label);
    }

    public String requireLine(String raw, String label, int maxChars) {
        String value = textProcessor.optionalSingleLine(raw, label, maxChars);
        if (value == null || value.isBlank()) {
            throw invalid(label + " 不能为空");
        }
        return value;
    }

    public String optionalLine(String raw, String label, int maxChars) {
        return textProcessor.optionalSingleLine(raw, label, maxChars);
    }

    public String optionalMulti(String raw, String label, int maxChars) {
        return textProcessor.optionalMultiLine(raw, label, maxChars);
    }

    public String requireMulti(String raw, String label, int maxChars) {
        String value = textProcessor.optionalMultiLine(raw, label, maxChars);
        if (value == null || value.isBlank()) {
            throw invalid(label + " 不能为空");
        }
        return value;
    }

    public ValidatedAsset validateAsset(String rawType, String rawName, String rawIdentifier,
                                        String rawDetail, String rawUrl) {
        String type = requireLine(rawType, "资产类型 assetType", 24).toUpperCase(Locale.ROOT);
        if (!ASSET_TYPES.contains(type)) {
            throw invalid("资产类型 assetType 不合法，可选值：API/DATA_TABLE/PROCESS/DOC_LINK");
        }
        String name = requireLine(rawName, "资产名称 name", ASSET_NAME_MAX);
        String identifier = optionalLine(rawIdentifier, "资产标识 identifier", ASSET_IDENTIFIER_MAX);
        String detail = optionalMulti(rawDetail, "资产说明 detail", ASSET_DETAIL_MAX);
        String url = optionalLine(rawUrl, "资产链接 url", ASSET_URL_MAX);
        if ("DOC_LINK".equals(type)) {
            if (url == null) {
                throw invalid("DOC_LINK 类型资产必须提供 http/https url");
            }
            validateHttpUrl(url);
        } else if (url != null) {
            throw invalid("仅 DOC_LINK 类型资产允许提供 url");
        }
        return new ValidatedAsset(type, name, identifier, detail, url);
    }

    public ValidatedCodeRef validateCodeRef(String rawPath, String rawQualifiedName) {
        if (rawPath != null && rawPath.codePoints().anyMatch(c -> c < 0x20 || c == 0x7f)) {
            throw new BizException(ErrorCode.PATH_FORBIDDEN, "路径包含控制字符");
        }
        String cleanedPath = requireLine(rawPath, "文件路径 filePath", CODE_PATH_MAX);
        String path = FileTreeService.normalizePath(cleanedPath);
        String qualifiedName = requireLine(rawQualifiedName, "全限定名 qualifiedName", CODE_QUALIFIED_NAME_MAX);
        if (qualifiedName.codePoints().anyMatch(Character::isWhitespace)) {
            throw invalid("全限定名 qualifiedName 不能包含空白字符");
        }
        return new ValidatedCodeRef(path, qualifiedName, refKey(path, qualifiedName));
    }

    public Baseline baseline(Long repositoryId) {
        RepositorySnapshot snapshot = snapshotMapper.findLatestByRepositoryId(repositoryId);
        if (snapshot == null) {
            return new Baseline(null, null, null);
        }
        IndexJob job = indexJobMapper.findLatestSuccessBySnapshotId(snapshot.getId());
        return new Baseline(snapshot.getId(), snapshot.getCommitSha(), job == null ? null : job.getId());
    }

    public RefCheck validate(Long repositoryId, String filePath, String qualifiedName) {
        Baseline baseline = baseline(repositoryId);
        if (baseline.snapshotId() == null) {
            return new RefCheck(NO_SNAPSHOT, null, null);
        }
        if (baseline.indexJobId() == null) {
            return new RefCheck(NO_INDEX, baseline.snapshotId(), null);
        }
        boolean found = codeSymbolMapper.countByJobPathAndQualifiedName(
                baseline.indexJobId(), filePath, qualifiedName) > 0;
        return new RefCheck(found ? FOUND : NOT_FOUND, baseline.snapshotId(), baseline.indexJobId());
    }

    public static String refKey(String filePath, String qualifiedName) {
        return sha256Hex(filePath + "\n" + qualifiedName);
    }

    public static Map<String, Object> detail(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private static void validateHttpUrl(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (Exception e) {
            throw invalid("url 不是合法的 URI");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw invalid("url 仅支持 http/https 协议");
        }
        if (uri.isOpaque() || uri.getHost() == null || uri.getHost().isBlank()) {
            throw invalid("url 必须包含合法主机名");
        }
        if (uri.getUserInfo() != null) {
            throw invalid("url 不允许包含用户信息（userinfo）");
        }
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }

    public record ValidatedAsset(String assetType, String name, String identifier, String detail, String url) {
    }

    public record ValidatedCodeRef(String filePath, String qualifiedName, String refKey) {
    }

    public record Baseline(Long snapshotId, String snapshotCommitSha, Long indexJobId) {
    }

    public record RefCheck(String status, Long snapshotId, Long indexJobId) {
    }
}
