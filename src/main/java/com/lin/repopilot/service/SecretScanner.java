package com.lin.repopilot.service;

import com.lin.repopilot.config.AppProperties;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Deterministic, content-level secret scanner. Only masked snippets (first two and last two
 * characters of the credential value) are ever produced; full values and raw lines are never
 * stored or logged. Java files and a small allow-list of configuration files are scanned; sensitive
 * file names are filtered by the caller before any content is read.
 */
@Component
public class SecretScanner {

    public static final String TYPE_PRIVATE_KEY = "PRIVATE_KEY";
    public static final String TYPE_API_KEY = "API_KEY";
    public static final String TYPE_TOKEN = "TOKEN";
    public static final String TYPE_SECRET = "SECRET";
    public static final String TYPE_PASSWORD = "PASSWORD";

    private static final String PRIVATE_KEY_MASK = "-----BEGIN ***PRIVATE KEY-----";

    private static final Pattern PRIVATE_KEY_BEGIN = Pattern.compile(
            "-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED |PGP )?PRIVATE KEY-----");

    private static final Set<String> CONFIG_EXTENSIONS = Set.of(
            "properties", "yml", "yaml", "json", "xml", "toml", "ini", "cfg", "conf");

    private static final Pattern PLACEHOLDER = Pattern.compile(
            "^(?:\\*+|x+|X+|your[_-].*|change[_-]?me|changeme|example|placeholder|dummy|sample|"
                    + "none|null|true|false)$",
            Pattern.CASE_INSENSITIVE);

    private static final List<Rule> RULES = List.of(
            new Rule(TYPE_PRIVATE_KEY,
                    Pattern.compile("-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED |PGP )?PRIVATE KEY-----"),
                    0),
            new Rule(TYPE_API_KEY,
                    Pattern.compile("\\b(?:api[_-]?key|apikey|access[_-]?key(?:[_-]?id)?|"
                            + "secret[_-]?access[_-]?key)\\b\\s*[:=]\\s*[\"']?([A-Za-z0-9_\\-]{12,})",
                            Pattern.CASE_INSENSITIVE),
                    1),
            new Rule(TYPE_TOKEN,
                    Pattern.compile("\\b(?:token|access[_-]?token|auth[_-]?token|refresh[_-]?token|"
                            + "api[_-]?token)\\b\\s*[:=]\\s*[\"']?([A-Za-z0-9._~+/=\\-]{8,})",
                            Pattern.CASE_INSENSITIVE),
                    1),
            new Rule(TYPE_SECRET,
                    Pattern.compile("\\b(?:secret|client[_-]?secret|secret[_-]?key|app[_-]?secret)\\b"
                            + "\\s*[:=]\\s*[\"']?([^\\s\"';,}]{8,})",
                            Pattern.CASE_INSENSITIVE),
                    1),
            new Rule(TYPE_PASSWORD,
                    Pattern.compile("\\b(?:password|passwd|pwd)\\b\\s*[:=]\\s*[\"']?([^\\s\"';,}]{4,})",
                            Pattern.CASE_INSENSITIVE),
                    1),
            new Rule(TYPE_TOKEN,
                    Pattern.compile("(?<![A-Za-z0-9_])(ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})"),
                    1),
            new Rule(TYPE_API_KEY,
                    Pattern.compile("(?<![A-Za-z0-9_])(sk-[A-Za-z0-9]{20,}|AKIA[0-9A-Z]{16})"),
                    1));

    public SecretScanner(AppProperties properties) {
        validateConfig(properties.getSecret());
    }

    public static void validateConfig(AppProperties.Secret cfg) {
        if (cfg == null) {
            throw new IllegalStateException("repopilot.secret 配置缺失");
        }
        if (cfg.getMaxFindings() < 1 || cfg.getMaxFindings() > 2000) {
            throw new IllegalStateException("repopilot.secret.max-findings 必须在 1-2000 之间");
        }
        if (cfg.getMaxFileBytes() < 512 || cfg.getMaxFileBytes() > 2 * 1024 * 1024) {
            throw new IllegalStateException("repopilot.secret.max-file-bytes 必须在 512-2097152 之间");
        }
        if (cfg.getMaxLineChars() < 100 || cfg.getMaxLineChars() > 5000) {
            throw new IllegalStateException("repopilot.secret.max-line-chars 必须在 100-5000 之间");
        }
        if (cfg.getMaxSnippetChars() < 16 || cfg.getMaxSnippetChars() > 120) {
            throw new IllegalStateException("repopilot.secret.max-snippet-chars 必须在 16-120 之间");
        }
        if (cfg.getMaxFindingsPerFile() < 1 || cfg.getMaxFindingsPerFile() > cfg.getMaxFindings()) {
            throw new IllegalStateException("repopilot.secret.max-findings-per-file 必须在 1 与 max-findings 之间");
        }
    }

    public record ScanFile(String path, String content) {
    }

    public record Finding(String path, int line, String type, String maskedSnippet) {
    }

    public record ScanResult(List<Finding> findings, int filesScanned, int filesSkippedSensitive,
                             boolean truncated) {
        public static ScanResult empty(int filesSkippedSensitive) {
            return new ScanResult(List.of(), 0, filesSkippedSensitive, false);
        }
    }

    private record Rule(String type, Pattern pattern, int valueGroup) {
    }

    private record RawMatch(int start, int end, String type, String value) {
    }

    /**
     * True for the non-sensitive configuration file types that are read for secret scanning only.
     * Sensitive names (.env, keys, certificates) are rejected separately by SensitiveRules before
     * any content is read, so they never reach this method.
     */
    public static boolean isSecretScanConfig(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        int slash = lower.lastIndexOf('/');
        String name = slash >= 0 ? lower.substring(slash + 1) : lower;
        if (name.equals(".env.example") || name.equals(".env.sample")) {
            return true;
        }
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) {
            return false;
        }
        return CONFIG_EXTENSIONS.contains(name.substring(dot + 1));
    }

    public ScanResult scan(List<ScanFile> files, int filesSkippedSensitive, AppProperties.Secret cfg) {
        List<Finding> findings = new ArrayList<>();
        boolean truncated = false;
        int filesScanned = 0;
        if (files == null || files.isEmpty()) {
            return new ScanResult(findings, 0, filesSkippedSensitive, false);
        }
        outer:
        for (ScanFile file : files) {
            if (file == null || file.path() == null || file.content() == null) {
                continue;
            }
            filesScanned++;
            List<String> lines = TextLines.lines(file.content());
            int perFile = 0;
            for (int i = 0; i < lines.size(); i++) {
                String rawLine = lines.get(i);
                String line = rawLine.length() > cfg.getMaxLineChars()
                        ? rawLine.substring(0, cfg.getMaxLineChars()) : rawLine;
                for (RawMatch match : findMatches(line)) {
                    if (findings.size() >= cfg.getMaxFindings()) {
                        truncated = true;
                        break outer;
                    }
                    if (perFile >= cfg.getMaxFindingsPerFile()) {
                        truncated = true;
                        break;
                    }
                    findings.add(new Finding(file.path(), i + 1, match.type(),
                            maskedFor(match, cfg.getMaxSnippetChars())));
                    perFile++;
                }
            }
        }
        return new ScanResult(List.copyOf(findings), filesScanned, filesSkippedSensitive, truncated);
    }

    /**
     * Masks credentials in arbitrary text (for example sandbox logs) without changing non-secret
     * text. Placeholders such as ${ENV_VAR} are left untouched.
     */
    public String redactText(String text, int maxSnippetChars) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String[] lines = text.split("\n", -1);
        StringBuilder out = new StringBuilder(text.length());
        boolean inPrivateKey = false;
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                out.append('\n');
            }
            String line = lines[i];
            if (inPrivateKey) {
                if (isPrivateKeyEnd(line)) {
                    out.append(line);
                    inPrivateKey = false;
                } else {
                    out.append("****");
                }
                continue;
            }
            out.append(redactLine(line, maxSnippetChars));
            if (PRIVATE_KEY_BEGIN.matcher(line).find() && !isPrivateKeyEnd(line)) {
                inPrivateKey = true;
            }
        }
        return out.toString();
    }

    private static boolean isPrivateKeyEnd(String line) {
        return line.contains("-----END ") && line.contains("PRIVATE KEY-----");
    }

    public String redactLine(String line, int maxSnippetChars) {
        if (line == null || line.isEmpty()) {
            return line;
        }
        List<RawMatch> matches = findMatches(line);
        if (matches.isEmpty()) {
            return line;
        }
        StringBuilder sb = new StringBuilder(line);
        for (int i = matches.size() - 1; i >= 0; i--) {
            RawMatch match = matches.get(i);
            sb.replace(match.start(), match.end(), maskedFor(match, maxSnippetChars));
        }
        return sb.toString();
    }

    public static String maskValue(String value, int maxSnippetChars) {
        if (value == null) {
            return "";
        }
        String masked;
        if (value.length() <= 4) {
            masked = "****";
        } else {
            masked = value.substring(0, 2) + "***" + value.substring(value.length() - 2);
        }
        return masked.length() > maxSnippetChars ? masked.substring(0, maxSnippetChars) : masked;
    }

    private static String maskedFor(RawMatch match, int maxSnippetChars) {
        if (TYPE_PRIVATE_KEY.equals(match.type())) {
            return PRIVATE_KEY_MASK;
        }
        return maskValue(match.value(), maxSnippetChars);
    }

    private List<RawMatch> findMatches(String line) {
        List<RawMatch> matches = new ArrayList<>();
        boolean[] used = new boolean[line.length()];
        for (Rule rule : RULES) {
            Matcher matcher = rule.pattern().matcher(line);
            while (matcher.find()) {
                int start = rule.valueGroup() > 0 ? matcher.start(rule.valueGroup()) : matcher.start();
                int end = rule.valueGroup() > 0 ? matcher.end(rule.valueGroup()) : matcher.end();
                if (start < 0 || end <= start) {
                    continue;
                }
                String value = line.substring(start, end);
                if (rule.valueGroup() > 0 && isPlaceholder(value)) {
                    continue;
                }
                if (overlaps(used, start, end)) {
                    continue;
                }
                for (int i = start; i < end; i++) {
                    used[i] = true;
                }
                matches.add(new RawMatch(start, end, rule.type(), value));
            }
        }
        matches.sort(Comparator.comparingInt(RawMatch::start));
        return matches;
    }

    private static boolean overlaps(boolean[] used, int start, int end) {
        for (int i = start; i < end; i++) {
            if (used[i]) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPlaceholder(String value) {
        String trimmed = value.trim();
        if (trimmed.startsWith("${") || trimmed.startsWith("{{") || trimmed.startsWith("<")
                || trimmed.startsWith("$(")) {
            return true;
        }
        return PLACEHOLDER.matcher(trimmed).matches();
    }
}
