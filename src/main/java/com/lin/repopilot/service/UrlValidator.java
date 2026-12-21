package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.model.dto.ParsedRepo;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class UrlValidator {

    private static final Pattern OWNER_PATTERN = Pattern.compile("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$");
    private static final Pattern NAME_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,100}$");
    private static final Pattern ALL_DOTS = Pattern.compile("^\\.+$");

    public ParsedRepo parse(String rawUrl) {
        if (rawUrl == null) {
            throw invalid("仓库地址不能为空");
        }
        String raw = rawUrl;
        if (raw.isEmpty() || raw.chars().anyMatch(c -> c <= 0x20 || c == 0x7f)) {
            throw invalid("仓库地址包含空白或控制字符");
        }
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException e) {
            throw invalid("仓库地址不是合法 URL");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw invalid("只允许 https 协议");
        }
        if (uri.getRawUserInfo() != null || uri.getPort() != -1
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw invalid("仓库地址不允许携带用户信息、端口、查询串或片段");
        }
        if (uri.getHost() == null || !"github.com".equalsIgnoreCase(uri.getHost())) {
            throw invalid("只允许 github.com 主机");
        }
        String rawPath = uri.getRawPath();
        if (rawPath == null || rawPath.contains("%") || rawPath.contains("\\")) {
            throw invalid("仓库路径不合法");
        }
        String path = rawPath.startsWith("/") ? rawPath.substring(1) : rawPath;
        if (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        String[] segments = path.split("/", -1);
        if (segments.length != 2) {
            throw invalid("仓库地址必须为 https://github.com/{owner}/{repo}");
        }
        String owner = segments[0];
        String name = segments[1];
        if (name.endsWith(".git")) {
            name = name.substring(0, name.length() - 4);
        }
        if (owner.isEmpty() || name.isEmpty()) {
            throw invalid("owner 或仓库名不能为空");
        }
        if (!OWNER_PATTERN.matcher(owner).matches()) {
            throw invalid("owner 不合法（仅允许字母数字和连字符，且不能以连字符开头或结尾）");
        }
        if (!NAME_PATTERN.matcher(name).matches() || name.equals(".") || name.equals("..")
                || ALL_DOTS.matcher(name).matches()) {
            throw invalid("仓库名不合法");
        }
        return new ParsedRepo(owner, name, "https://github.com/" + owner + "/" + name + ".git");
    }

    private BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_URL, message);
    }
}
